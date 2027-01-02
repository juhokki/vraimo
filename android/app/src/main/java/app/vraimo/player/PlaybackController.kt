// Media3's extractor, data source and load-policy APIs used here are marked unstable.
@file:OptIn(UnstableApi::class)

package app.vraimo.player

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.net.toUri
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
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import app.vraimo.data.parseErrorBody
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
/** How long a stream error message stays (spec CHD-13). */
private const val ERROR_MESSAGE_MS = 3_000L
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
/** Why the stream failed: [message] ends playback; [cause] is shown while retrying (spec CHD-13). */
private data class Failure(val status: Int?, val message: String, val explained: Boolean, val cause: String? = null)

/**
 * A point on live TV's MPEG-TS stream (spec CHD-13): the stream ([id], from `X-Stream-Id`) and a time on its clock
 * ([ms]). A response's `X-Stream-Time` is where its data starts, so player position + that = stream time.
 */
private data class StreamPoint(val id: String, val ms: Long)

private const val TAG = "PlaybackController"

/** How long a reconnected stream may take to buffer past the last frame shown before playing on without it. */
private const val RESUME_WAIT_MS = 10_000L
/** Buffered past the resume point before jumping there, so playback doesn't stall at once. */
private const val RESUME_MARGIN_MS = 500L

/**
 * The live MPEG-TS stream can't be seeked, so the player would always start a reconnected stream at its first frame.
 * It says it can be, at byte 0 only: the player then jumps within what it has buffered (decoding from the keyframe
 * without showing the frames before the target), which is all a reconnect needs (CHD-13).
 */
private object BufferSeekMap : SeekMap {
    override fun isSeekable() = true
    override fun getDurationUs() = C.TIME_UNSET
    override fun getSeekPoints(timeUs: Long) = SeekMap.SeekPoints(SeekPoint.START)
}

private class BufferSeekableExtractor(private val inner: Extractor) : Extractor by inner {
    override fun init(output: ExtractorOutput) = inner.init(object : ExtractorOutput by output {
        override fun seekMap(seekMap: SeekMap) = output.seekMap(BufferSeekMap)
    })
}

private class BufferSeekableExtractorsFactory(private val inner: ExtractorsFactory) : ExtractorsFactory {
    override fun createExtractors(): Array<Extractor> = inner.createExtractors().map(::BufferSeekableExtractor).toTypedArray()
    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        inner.createExtractors(uri, responseHeaders).map(::BufferSeekableExtractor).toTypedArray()
}

/** Live TV's stream isn't retried by the player itself (it would replay from the keyframe): failures reach [recover]. */
private object NoRetry : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo) = C.TIME_UNSET
}

/**
 * ExoPlayer wrapper; port of web/src/components/VideoPlayer.tsx.
 * Owned by a ViewModel so playback survives configuration changes.
 */
@OptIn(UnstableApi::class)
class PlaybackController(
    context: Context,
    private val http: OkHttpClient,
    parentScope: CoroutineScope,
) {
    /** Its own work, ended by [release]: a player may outlive the screen that made it (spec CH-21). */
    private val scope = CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[Job]))

    // Every subtitle track of the TS segments reaches the player (see MultiTrackHlsExtractorFactory).
    private val sourceFactory = HlsMediaSource.Factory(OkHttpDataSource.Factory(http))
        .setExtractorFactory(MultiTrackHlsExtractorFactory())

    /** Where the current response of live TV's stream starts (its headers); null until it answers. */
    @Volatile private var streamStart: StreamPoint? = null

    // Live TV's MPEG-TS stream (spec CHD-04). Its TS reader keeps every subtitle stream (single PMT mode), and
    // closed captions only as declared (none), instead of an empty CEA-608 track.
    private val tsSourceFactory = ProgressiveMediaSource.Factory(
        OkHttpDataSource.Factory(
            http.newBuilder().addInterceptor { chain ->
                val response = chain.proceed(chain.request())
                val id = response.header("X-Stream-Id")
                val ms = response.header("X-Stream-Time")?.toLongOrNull()
                if (response.isSuccessful && id != null && ms != null) streamStart = StreamPoint(id, ms)
                response
            }.build(),
        ),
        BufferSeekableExtractorsFactory(
            DefaultExtractorsFactory()
                .setTsExtractorFlags(
                    DefaultTsPayloadReaderFactory.FLAG_IGNORE_SPLICE_INFO_STREAM or DefaultTsPayloadReaderFactory.FLAG_OVERRIDE_CAPTION_DESCRIPTORS,
                )
                .setSubtitleParserFactory(DvbHeaderSubtitleParserFactory()),
        ),
    ).setLoadErrorHandlingPolicy(NoRetry)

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

    /** A stream error playback carries on from, shown briefly by the full players (spec CHD-13); null = none. */
    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()
    private var errorJob: Job? = null

    /** A newer message replaces the shown one and gets its own 3 seconds; null hides it. */
    private fun showError(text: String?) {
        errorJob?.cancel()
        _errorMessage.value = text
        if (text != null) {
            errorJob = scope.launch {
                delay(ERROR_MESSAGE_MS)
                _errorMessage.value = null
            }
        }
    }

    /** Playing is wanted but the player waits for media: the first picture, or more after a stall (PC-08). */
    private val _buffering = MutableStateFlow(false)
    val buffering: StateFlow<Boolean> = _buffering.asStateFlow()

    /** Playing, or loading or reconnecting to play: the screen stays on (spec PC-09). */
    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    private val _ui = MutableStateFlow(PlayerUiState())
    val ui: StateFlow<PlayerUiState> = _ui.asStateFlow()

    private fun publish() {
        _buffering.value = player.playWhenReady && player.playbackState == Player.STATE_BUFFERING
        _active.value = resuming || recovering || _reconnecting.value ||
            (player.playWhenReady && player.playbackState.let { it == Player.STATE_BUFFERING || it == Player.STATE_READY })
        _ui.value = PlayerUiState(
            // Held while resuming after a reconnect: that isn't a pause.
            paused = !player.playWhenReady && !resuming,
            positionMs = player.currentPosition.coerceAtLeast(0),
            durationMs = player.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0) ?: 0,
            muted = player.volume == 0f,
        )
    }

    fun togglePlay() {
        if (resuming) {
            // Shown as playing while it resumes: pausing then means stop waiting and stay paused.
            cancelResume()
            player.playWhenReady = false
            return
        }
        player.playWhenReady = !player.playWhenReady
    }

    fun seekTo(positionMs: Long) {
        val duration = player.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
        player.seekTo(positionMs.coerceIn(0, duration))
        publish()
    }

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
                    mediaRetried = false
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
                if (liveTs) Log.w(TAG, "Live stream ended at ${player.currentPosition} ms")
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
        liveTs = url.toUri().lastPathSegment?.endsWith(".ts") == true
        startPositionMs = startSeconds?.let { (it * 1000).toLong() }
        enforced = false
        mediaRetried = false
        attempt = 0
        recovering = false
        _reconnecting.value = false
        showError(null)
        cancelResume()
        resumeAt = null
        streamStart = null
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

    /**
     * Loads the stream again after a failure. The MPEG-TS stream is opened anew: the server sends it from its latest
     * keyframe, which is usually before the last frame shown, so it continues from that frame instead (CHD-13).
     */
    private fun reload() {
        val url = src ?: return
        if (!liveTs) {
            player.prepare()
            return
        }
        // The last frame shown, on the stream's clock. A retry that failed before showing anything keeps the earlier one.
        streamStart?.let { start ->
            val shown = StreamPoint(start.id, start.ms + player.currentPosition.coerceAtLeast(0))
            val earlier = resumeAt
            resumeAt = if (earlier != null && earlier.id == shown.id && earlier.ms >= shown.ms) earlier else shown
        }
        streamStart = null
        // The server sends from the kept keyframe before that frame (or, no longer kept, its latest keyframe).
        val target = resumeAt
        val resumeUrl = if (target == null) url else url.toUri().buildUpon()
            .appendQueryParameter("stream", target.id)
            .appendQueryParameter("from", target.ms.toString())
            .build().toString()
        player.setMediaSource(createSource(resumeUrl))
        player.prepare()
        target?.let(::resumeFrom)
    }

    /** The last frame shown before the stream broke: where a reconnect continues (CHD-13). */
    private var resumeAt: StreamPoint? = null
    private var resumeJob: Job? = null
    /** Held (not playing) until the reconnected stream has buffered past [resumeAt]. */
    private var resuming = false

    /**
     * Holds playback until the new response has buffered past [target], then jumps there within the buffer. Plays on
     * from the response's start when it is another stream (the server restarted it) or starts after the target.
     */
    private fun resumeFrom(target: StreamPoint) {
        cancelResume()
        val gen = generation
        resuming = true
        _reconnecting.value = true
        player.playWhenReady = false
        resumeJob = scope.launch {
            val deadline = System.currentTimeMillis() + RESUME_WAIT_MS
            var offset: Long? = null
            while (System.currentTimeMillis() < deadline) {
                val start = streamStart
                if (start != null) {
                    if (start.id != target.id || start.ms > target.ms) break
                    val wanted = target.ms - start.ms
                    if (player.bufferedPosition >= wanted + RESUME_MARGIN_MS) {
                        offset = wanted
                        break
                    }
                }
                delay(50)
            }
            if (gen != generation) return@launch
            val start = streamStart
            Log.i(TAG, if (offset != null) "Reconnected: continuing at ${target.ms} ms, skipping ${offset} ms shown before"
                else "Reconnected: playing from the start (stream ${if (start?.id == target.id) "starts at ${start.ms} ms, after ${target.ms} ms" else "changed or didn't answer"})")
            offset?.let(player::seekTo)
            resuming = false
            resumeAt = null
            player.playWhenReady = true
        }
    }

    private fun cancelResume() {
        resumeJob?.cancel()
        resumeJob = null
        resuming = false
    }

    fun stop() {
        generation++
        recovering = false
        _reconnecting.value = false
        showError(null)
        cancelResume()
        resumeAt = null
        src = null
        player.stop()
        player.clearMediaItems()
        publish()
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
        showError(null)
        cancelResume()
        resumeAt = null
        player.playWhenReady = false
        player.stop()
        publish()
    }

    fun release() {
        stop()
        player.release()
        scope.cancel()
    }

    private fun handleError(error: PlaybackException) {
        // Why streams break (diagnostics): the error and its innermost cause.
        val cause = generateSequence(error.cause) { it.cause }.lastOrNull()
        Log.w(TAG, "Playback error ${error.errorCodeName} at ${player.currentPosition} ms" +
            (cause?.let { ": ${it.javaClass.simpleName}: ${it.message}" } ?: ""))
        when {
            error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> {
                player.seekToDefaultPosition()
                player.prepare()
                return
            }
            error.errorCode in 4000..4999 && !mediaRetried -> {
                // Like hls.recoverMediaError(): reload in place once; failing again before playing is retried
                // with backoff (recover), and playing again allows this again (CHD-13).
                mediaRetried = true
                showError("Stream error · Video decoding error")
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
            val cause = failure.cause ?: if (failure.status != null) failure.message else "Network error"
            showError("Stream error · $cause · Reconnecting…")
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
        showError(null)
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
                        // The stream is fine, but its data couldn't be decoded (often a glitch in the provider's
                        // stream): retried like any hiccup; only when the retries run out is this the reason.
                        res.isSuccessful && error != null && error.errorCode in 4000..4999 ->
                            Failure(null, "This device could not decode the video", false, "Video decoding error")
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
