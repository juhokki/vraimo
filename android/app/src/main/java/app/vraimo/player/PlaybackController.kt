package app.vraimo.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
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
    private val sourceFactory = HlsMediaSource.Factory(OkHttpDataSource.Factory(http))

    val player: ExoPlayer = ExoPlayer.Builder(context, DefaultRenderersFactory(context).setEnableDecoderFallback(true))
        .setHandleAudioBecomingNoisy(true)
        .build()
        .apply { setWakeMode(C.WAKE_MODE_NETWORK) }

    /** (HTTP status or null, message) when playback fails for good. */
    var onFatal: ((Int?, String) -> Unit)? = null
    var onEnded: (() -> Unit)? = null

    private var src: String? = null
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

    init {
        player.addListener(object : Player.Listener {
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
                if (state == Player.STATE_ENDED) onEnded?.invoke()
            }

            override fun onPlayerError(error: PlaybackException) = handleError(error)
        })
    }

    val positionSeconds: Double get() = player.currentPosition / 1000.0

    /** Position when playback last failed. */
    var lastPositionSeconds = 0.0
        private set

    /** @param startSeconds where to start; null = live edge. */
    fun play(url: String, startSeconds: Double?) {
        generation++
        src = url
        startPositionMs = startSeconds?.let { (it * 1000).toLong() }
        enforced = false
        mediaRetried = false
        attempt = 0
        recovering = false
        _reconnecting.value = false
        val item = MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8).build()
        val source = sourceFactory.createMediaSource(item)
        val start = startPositionMs
        if (start != null) player.setMediaSource(source, start) else player.setMediaSource(source)
        player.prepare()
        player.playWhenReady = true
    }

    fun stop() {
        generation++
        recovering = false
        _reconnecting.value = false
        src = null
        player.stop()
        player.clearMediaItems()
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
                player.prepare()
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
    private fun recover(gen: Int, error: PlaybackException) {
        if (recovering) return
        val url = src ?: return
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
            if (gen == generation) player.prepare()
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

    private suspend fun describeFailure(url: String, error: PlaybackException): Failure =
        withContext(Dispatchers.IO) {
            try {
                http.newCall(Request.Builder().url(url).build()).execute().use { res ->
                    when {
                        // The stream is fine, but this device can't decode it: retrying won't help.
                        res.isSuccessful && error.errorCode in 4000..4999 ->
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
