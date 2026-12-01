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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.math.abs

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

    init {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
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

    /** Position when playback last failed (the player is reset afterwards). */
    var lastPositionSeconds = 0.0
        private set

    /** @param startSeconds where to start; null = live edge. */
    fun play(url: String, startSeconds: Double?) {
        generation++
        src = url
        startPositionMs = startSeconds?.let { (it * 1000).toLong() }
        enforced = false
        mediaRetried = false
        val item = MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8).build()
        val source = sourceFactory.createMediaSource(item)
        val start = startPositionMs
        if (start != null) player.setMediaSource(source, start) else player.setMediaSource(source)
        player.prepare()
        player.playWhenReady = true
    }

    fun stop() {
        generation++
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
        if (http != null) {
            val message = parseErrorBody(http.responseBody.decodeToString())
                ?: "Stream unavailable (${http.responseCode})"
            fail(gen, http.responseCode, message)
            return
        }
        // Ask the server why the stream failed (e.g. 410 "Stopped: a scheduled recording started").
        val url = src ?: return
        scope.launch {
            val (status, message) = describeFailure(url, error)
            fail(gen, status, message)
        }
    }

    private fun fail(gen: Int, status: Int?, message: String) {
        if (gen != generation) return
        lastPositionSeconds = positionSeconds
        stop()
        onFatal?.invoke(status, message)
    }

    private suspend fun describeFailure(url: String, error: PlaybackException): Pair<Int?, String> =
        withContext(Dispatchers.IO) {
            try {
                http.newCall(Request.Builder().url(url).build()).execute().use { res ->
                    if (res.isSuccessful) {
                        null to if (error.errorCode in 4000..4999) {
                            "This device could not decode the video (${error.errorCodeName})"
                        } else {
                            "Playback error (${error.errorCodeName})"
                        }
                    } else {
                        res.code to (parseErrorBody(res.body.string()) ?: "Stream unavailable (${res.code})")
                    }
                }
            } catch (_: Exception) {
                null to "Network error"
            }
        }
}
