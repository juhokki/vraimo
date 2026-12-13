package app.vraimo.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import app.vraimo.data.parseErrorBody
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.math.abs

/** Waits before each reconnect attempt: about 30 s in all before giving up (spec CHD-13). */
private val RETRY_DELAYS_MS = listOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L)
private const val CONNECTION_LOST = "Connection to the stream was lost"

/** What the custom player controls show. [paused] = the user paused (not just buffering). */
data class PlayerUiState(
    val paused: Boolean = true,
    val positionMs: Long = 0,
    /** 0 while unknown; grows while a recording is still being written. */
    val durationMs: Long = 0,
    val muted: Boolean = false,
)

/**
 * An audio or subtitle track as the server lists it: its language (ISO 639-2, e.g. "fin") and its position among
 * the tracks of that language (regular and hearing impaired, for example). Language and position, not the stream's
 * index, because the player lists only the formats it can play and numbers renditions its own way.
 */
data class TrackPick(val language: String?, val ordinal: Int)

/** The pick for track [index] of [tracks] (each with its index and language), or null when it isn't there. */
fun <T> trackPick(tracks: List<T>, index: Int?, indexOf: (T) -> Int, languageOf: (T) -> String?): TrackPick? {
    val track = tracks.firstOrNull { indexOf(it) == index } ?: return null
    val language = languageOf(track)
    return TrackPick(language, tracks.filter { languageOf(it) == language }.indexOf(track))
}

/**
 * Media buffered before playback starts. Lower than ExoPlayer's default (2.5 s), so live TV starts sooner: the
 * server sends a live stream from its latest keyframe and then in real time. After a stall the default applies.
 */
private const val BUFFER_FOR_PLAYBACK_MS = 1_000

/** Why a stream failed; [explained] = the server gave a reason (4xx), so retrying won't help. */
private data class Failure(val status: Int?, val message: String, val explained: Boolean)

/**
 * ExoPlayer wrapper; port of web/src/components/VideoPlayer.tsx.
 * Owned by a ViewModel so playback survives configuration changes.
 */
@OptIn(UnstableApi::class)
class PlaybackController(
    context: Context,
    private val http: OkHttpClient,
    private val scope: CoroutineScope,
) {
    // Every subtitle track of the TS segments reaches the player (see MultiTrackHlsExtractorFactory).
    private val sourceFactory = HlsMediaSource.Factory(OkHttpDataSource.Factory(http))
        .setExtractorFactory(MultiTrackHlsExtractorFactory())

    // Live TV's MPEG-TS stream (spec CHD-04). Its TS reader keeps every subtitle stream (single PMT mode), and
    // closed captions only as declared (none), instead of an empty CEA-608 track.
    private val tsSourceFactory = ProgressiveMediaSource.Factory(
        OkHttpDataSource.Factory(http),
        DefaultExtractorsFactory().setTsExtractorFlags(
            DefaultTsPayloadReaderFactory.FLAG_IGNORE_SPLICE_INFO_STREAM or DefaultTsPayloadReaderFactory.FLAG_OVERRIDE_CAPTION_DESCRIPTORS,
        ),
    )

    val player: ExoPlayer = ExoPlayer.Builder(context, DefaultRenderersFactory(context).setEnableDecoderFallback(true))
        .setLoadControl(
            DefaultLoadControl.Builder().setBufferDurationsMs(
                DefaultLoadControl.DEFAULT_MIN_BUFFER_MS,
                DefaultLoadControl.DEFAULT_MAX_BUFFER_MS,
                BUFFER_FOR_PLAYBACK_MS,
                DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
            ).build(),
        )
        .setHandleAudioBecomingNoisy(true)
        .build()
        .apply { setWakeMode(C.WAKE_MODE_NETWORK) }

    /** (HTTP status or null, message) when playback fails for good. */
    var onFatal: ((Int?, String) -> Unit)? = null
    var onEnded: (() -> Unit)? = null

    private var src: String? = null
    /** Where to ask why the stream failed (the playlist, for the MPEG-TS stream); null = [src]. */
    private var statusUrl: String? = null
    /** [src] is live TV's MPEG-TS stream: it only ends when it stops, and reconnects as a new stream. */
    private var liveTs = false
    private var startPositionMs: Long? = null
    private var enforced = false
    private var mediaRetried = false
    private var generation = 0
    /** Reconnect attempts since playback last ran. */
    private var attempt = 0
    private var recovering = false

    /** Retrying after a hiccup: the last frame stays on screen with a "Reconnecting…" overlay. */
    private val _reconnecting = MutableStateFlow(false)
    val reconnecting: StateFlow<Boolean> = _reconnecting.asStateFlow()

    /** Playing is wanted but the player waits for media: the first picture, or more after a stall (PC-08). */
    private val _buffering = MutableStateFlow(false)
    val buffering: StateFlow<Boolean> = _buffering.asStateFlow()

    private val _ui = MutableStateFlow(PlayerUiState())
    val ui: StateFlow<PlayerUiState> = _ui.asStateFlow()

    private fun publish() {
        _buffering.value = player.playWhenReady && player.playbackState == Player.STATE_BUFFERING
        _ui.value = PlayerUiState(
            paused = !player.playWhenReady,
            positionMs = player.currentPosition.coerceAtLeast(0),
            durationMs = player.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0) ?: 0,
            muted = player.volume == 0f,
        )
    }

    fun togglePlay() {
        player.playWhenReady = !player.playWhenReady
    }

    fun seekTo(positionMs: Long) {
        val duration = player.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
        player.seekTo(positionMs.coerceIn(0, duration))
        publish()
    }

    fun skip(deltaMs: Long) = seekTo(player.currentPosition + deltaMs)

    /** Mutes this player only; the level itself is the device's hardware volume. */
    fun toggleMute() {
        player.volume = if (player.volume == 0f) 1f else 0f
        publish()
    }

    init {
        // The position moves without player events: refresh it twice a second while playing.
        scope.launch {
            while (true) {
                delay(500)
                if (player.isPlaying) publish()
            }
        }
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = publish()

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                // Playing again: later hiccups get the full set of attempts.
                if (isPlaying) {
                    attempt = 0
                    _reconnecting.value = false
                }
                // Growing playlists look "live", so the player may jump to the newest segment; pull back once.
                val start = startPositionMs
                if (isPlaying && !enforced && start != null) {
                    enforced = true
                    if (abs(player.currentPosition - start) > 3_000) player.seekTo(start)
                }
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state != Player.STATE_ENDED) return
                // A live stream ends only when the server stops it or the connection breaks: ask why (CHD-13).
                if (liveTs) recover(generation, null) else onEnded?.invoke()
            }

            override fun onPlayerError(error: PlaybackException) = handleError(error)

            override fun onTracksChanged(tracks: Tracks) {
                applyAudio(tracks)
                applySubtitles(tracks)
            }
        })
    }

    private var subtitles: TrackPick? = null

    /**
     * Which subtitles to show (spec CHD-15, PLY-09); null = off. Streams carry every DVB subtitle track and the
     * player draws the chosen one, so this switches at once, without touching the stream. Applied again whenever
     * the stream's tracks change (e.g. once they are known after starting).
     */
    fun setSubtitles(pick: TrackPick?) {
        subtitles = pick
        applySubtitles(player.currentTracks)
    }

    private var audio: TrackPick? = null

    /**
     * Which audio track to play (spec CHD-15, PLY-09); null = the stream's default. Streams carry every audio track
     * (as its own HLS rendition, or its own stream in live TV's MPEG-TS), so this switches at once, without touching
     * the stream.
     */
    fun setAudio(pick: TrackPick?) {
        audio = pick
        applyAudio(player.currentTracks)
    }

    private fun applyAudio(tracks: Tracks) {
        val options = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO && it.isSupported }
            .flatMap { g -> (0 until g.length).map { g to it } }
        val target = audio?.takeIf { options.size > 1 }?.let { pick ->
            val language = pick.language?.let(Util::normalizeLanguageCode)
            val candidates = if (language == null) options else options.filter { (g, i) ->
                g.getTrackFormat(i).language?.let(Util::normalizeLanguageCode) == language
            }
            candidates.getOrNull(pick.ordinal) ?: candidates.firstOrNull()
        }
        val builder = player.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_AUDIO)
        if (target != null) builder.setOverrideForType(TrackSelectionOverride(target.first.mediaTrackGroup, target.second))
        val params = builder.build()
        if (params != player.trackSelectionParameters) player.trackSelectionParameters = params
    }

    private fun applySubtitles(tracks: Tracks) {
        // HLS always lists CEA-608 closed captions too (usually empty); the subtitle streams are the other text tracks.
        val captions = setOf(MimeTypes.APPLICATION_CEA608, MimeTypes.APPLICATION_CEA708)
        val groups = tracks.groups.filter {
            it.type == C.TRACK_TYPE_TEXT && it.isSupported && it.mediaTrackGroup.getFormat(0).sampleMimeType !in captions
        }
        val group = subtitles?.let { pick ->
            val language = pick.language?.let(Util::normalizeLanguageCode)
            val candidates = if (language == null) groups else groups.filter {
                it.mediaTrackGroup.getFormat(0).language?.let(Util::normalizeLanguageCode) == language
            }
            candidates.getOrNull(pick.ordinal) ?: candidates.firstOrNull()
        }
        val builder = player.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT)
        if (group == null) {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        } else {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0))
        }
        val params = builder.build()
        // Setting parameters reports the tracks again; only set them when something changes.
        if (params != player.trackSelectionParameters) player.trackSelectionParameters = params
    }

    val positionSeconds: Double get() = player.currentPosition / 1000.0

    /** Position when playback last failed. */
    var lastPositionSeconds = 0.0
        private set

    /**
     * @param startSeconds where to start; null = live edge.
     * @param statusUrl where to ask why the stream failed, when not [url] itself (live TV's MPEG-TS stream).
     */
    fun play(url: String, startSeconds: Double?, statusUrl: String? = null) {
        generation++
        src = url
        this.statusUrl = statusUrl
        liveTs = Uri.parse(url).lastPathSegment?.endsWith(".ts") == true
        startPositionMs = startSeconds?.let { (it * 1000).toLong() }
        enforced = false
        mediaRetried = false
        attempt = 0
        recovering = false
        _reconnecting.value = false
        val start = startPositionMs
        if (start != null) player.setMediaSource(createSource(url), start) else player.setMediaSource(createSource(url))
        player.prepare()
        player.playWhenReady = true
    }

    private fun createSource(url: String): MediaSource =
        if (liveTs) {
            tsSourceFactory.createMediaSource(MediaItem.Builder().setUri(url).setMimeType(MimeTypes.VIDEO_MP2T).build())
        } else {
            sourceFactory.createMediaSource(MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8).build())
        }

    /** Loads the stream again after a failure. The MPEG-TS stream is opened anew: the server sends it from its latest keyframe. */
    private fun reload() {
        val url = src ?: return
        if (liveTs) player.setMediaSource(createSource(url))
        player.prepare()
    }

    fun stop() {
        generation++
        recovering = false
        _reconnecting.value = false
        src = null
        player.stop()
        player.clearMediaItems()
    }

    /**
     * Pauses and stops loading, keeping the media item and the last frame on screen (paused live TV, spec
     * CHD-19). Unlike a plain pause, the player no longer fetches the playlist, so the server can let the
     * viewer go. Play again with [play].
     */
    fun freeze() {
        generation++
        recovering = false
        _reconnecting.value = false
        player.playWhenReady = false
        player.stop()
        publish()
    }

    fun release() {
        stop()
        player.release()
    }

    private fun handleError(error: PlaybackException) {
        when {
            error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> {
                player.seekToDefaultPosition()
                player.prepare()
                return
            }
            error.errorCode in 4000..4999 && !mediaRetried -> {
                // Like hls.recoverMediaError(): one retry for decoder trouble.
                mediaRetried = true
                reload()
                return
            }
        }
        val gen = generation
        val http = generateSequence(error.cause) { it.cause }
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
            .firstOrNull()
        if (http != null && isExplained(http.responseCode)) {
            val message = parseErrorBody(http.responseBody.decodeToString())
                ?: "Stream unavailable (${http.responseCode})"
            fail(gen, http.responseCode, message)
            return
        }
        recover(gen, error)
    }

    /**
     * Asks the server why the stream failed (e.g. 410 "Stopped: a recording started"). A server reason
     * ends playback; anything else (network trouble, playlist still fine) is retried with backoff while
     * the last frame stays on screen. Fetching the playlist also keeps this viewer alive meanwhile.
     */
    private fun recover(gen: Int, error: PlaybackException?) {
        if (recovering) return
        val url = statusUrl ?: src ?: return
        recovering = true
        scope.launch {
            val failure = describeFailure(url, error)
            if (gen != generation) return@launch
            if (failure.explained || attempt >= RETRY_DELAYS_MS.size) {
                recovering = false
                _reconnecting.value = false
                fail(gen, failure.status, failure.message)
                return@launch
            }
            _reconnecting.value = true
            delay(RETRY_DELAYS_MS[attempt++])
            recovering = false
            if (gen == generation) reload()
        }
    }

    /** Playback failed for good. The player is left as it is, so the last frame stays behind any notice. */
    private fun fail(gen: Int, status: Int?, message: String) {
        if (gen != generation) return
        generation++
        lastPositionSeconds = positionSeconds
        player.playWhenReady = false
        onFatal?.invoke(status, message)
    }

    private fun isExplained(code: Int) = code in 400..499 && code != 429

    private suspend fun describeFailure(url: String, error: PlaybackException?): Failure =
        withContext(Dispatchers.IO) {
            try {
                http.newCall(Request.Builder().url(url).build()).execute().use { res ->
                    when {
                        // The stream is fine, but this device can't decode it: retrying won't help.
                        res.isSuccessful && error != null && error.errorCode in 4000..4999 ->
                            Failure(null, "This device could not decode the video (${error.errorCodeName})", true)
                        res.isSuccessful -> Failure(null, CONNECTION_LOST, false)
                        else -> Failure(
                            res.code,
                            parseErrorBody(res.body.string()) ?: "Stream unavailable (${res.code})",
                            isExplained(res.code),
                        )
                    }
                }
            } catch (_: Exception) {
                Failure(null, CONNECTION_LOST, false)
            }
        }
}
