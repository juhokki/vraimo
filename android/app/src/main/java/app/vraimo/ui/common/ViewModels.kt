package app.vraimo.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.vraimo.AppContainer
import app.vraimo.VraimoApp
import app.vraimo.data.ScheduleDefaults
import app.vraimo.data.StreamSession
import app.vraimo.data.VraimoApi
import app.vraimo.data.userMessage
import app.vraimo.player.PlaybackController
import androidx.media3.common.C
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.time.Instant

val LocalApi = staticCompositionLocalOf<VraimoApi> { error("No API") }

@Composable
inline fun <reified VM : ViewModel> vraimoViewModel(
    key: String? = null,
    crossinline create: (container: AppContainer, api: VraimoApi) -> VM,
): VM {
    val container = (LocalContext.current.applicationContext as VraimoApp).container
    val api = LocalApi.current
    return viewModel(key = key) { create(container, api) }
}

/** Channels.tsx */
class ChannelsViewModel(private val api: VraimoApi) : ViewModel() {
    val category = MutableStateFlow("")
    val search = MutableStateFlow("")
    var refreshing by mutableStateOf(false)
        private set

    val categories = Resource(viewModelScope) { api.categories() }
    val channels = Resource(viewModelScope) { api.channels(category.value.ifEmpty { null }) }
    val nowNext = NowNextLoader(viewModelScope, api)

    init {
        viewModelScope.launch { category.drop(1).collect { channels.reload() } }
    }

    fun refresh() {
        if (refreshing) return
        refreshing = true
        viewModelScope.launch {
            try {
                runCatching { api.channels(refresh = true) }
                categories.reload()
                channels.reload()
            } finally {
                refreshing = false
            }
        }
    }
}

/** ChannelDetail.tsx */
class ChannelDetailViewModel(
    val channelId: Int,
    private val container: AppContainer,
    private val api: VraimoApi,
) : ViewModel() {
    val channel = Resource(viewModelScope) { api.channel(channelId) }
    val epg = Resource(viewModelScope) { api.epg(channelId) }
    val status = Resource(viewModelScope, 10_000) { api.liveStatus() }
    val controller = PlaybackController(container.app, container.http, viewModelScope)

    var live by mutableStateOf<StreamSession?>(null)
        private set
    var liveError by mutableStateOf<String?>(null)
    var startingLive by mutableStateOf(false)
        private set
    var recordDefaults by mutableStateOf<ScheduleDefaults?>(null)
    var notice by mutableStateOf<String?>(null)

    init {
        controller.onFatal = { _, message ->
            live = null
            liveError = message
            status.refresh()
        }
    }

    fun watchLive() {
        if (startingLive) return
        startingLive = true
        liveError = null
        viewModelScope.launch {
            try {
                val session = api.startLive(channelId)
                live = session
                controller.play(api.resolve(session.playlistUrl), null)
            } catch (e: Exception) {
                liveError = e.userMessage()
            } finally {
                startingLive = false
            }
        }
    }

    /** Ends the live session (screen left, app backgrounded or player closed on TV). */
    fun stopLive() {
        val session = live ?: return
        live = null
        controller.stop()
        container.appScope.launch { runCatching { api.stopLive(session.sessionId) } }
    }

    fun recordNow(name: String) {
        recordDefaults = ScheduleDefaults(name, Instant.now(), 60)
    }

    override fun onCleared() {
        stopLive()
        controller.release()
    }
}

/** Schedules.tsx */
class SchedulesViewModel(val api: VraimoApi) : ViewModel() {
    val schedules = Resource(viewModelScope, 10_000) { api.schedules() }
}

/** Recordings.tsx */
class RecordingsViewModel(val api: VraimoApi) : ViewModel() {
    val recordings = Resource(viewModelScope, 10_000) { api.recordings() }
}

private const val MAX_AUTO_RESTARTS = 3
private const val SAVE_INTERVAL_MS = 3_000L
private const val END_MARGIN_MS = 10_000L

/** RecordingPlayer.tsx */
class RecordingPlayerViewModel(
    val recordingId: Int,
    private val container: AppContainer,
    private val api: VraimoApi,
) : ViewModel() {
    val recording = Resource(viewModelScope, 15_000) { api.recording(recordingId) }
    val controller = PlaybackController(container.app, container.http, viewModelScope)

    var session by mutableStateOf<StreamSession?>(null)
        private set
    var resumeAt by mutableStateOf<Double?>(null)
        private set
    var error by mutableStateOf<String?>(null)
    var stopped by mutableStateOf(false)
        private set
    private var position = 0.0
    private var restarts = 0

    init {
        controller.onFatal = { status, message ->
            session = null
            if (controller.lastPositionSeconds > 0) position = controller.lastPositionSeconds
            // 410 = server replaced the session (e.g. recording finished); resume from the same spot.
            if (status == 410 && restarts < MAX_AUTO_RESTARTS) {
                restarts++
                recording.refresh()
                start(position)
            } else {
                error = message
                stopped = true
            }
        }
        controller.onEnded = {
            viewModelScope.launch { container.resume.clear(recordingId) }
        }
        viewModelScope.launch {
            val saved = container.resume.load(recordingId)
            if (saved > 0) {
                resumeAt = saved.toDouble()
            } else {
                start(0.0)
            }
        }
        viewModelScope.launch {
            while (true) {
                delay(SAVE_INTERVAL_MS)
                if (session != null && controller.player.isPlaying) persistPosition(viewModelScope)
            }
        }
    }

    /** Restart point after an error: the last known position. */
    val retryPosition: Double get() = position

    fun start(from: Double) {
        error = null
        stopped = false
        resumeAt = null
        position = from
        viewModelScope.launch {
            try {
                val s = api.playRecording(recordingId)
                session = s
                controller.play(api.resolve(s.playlistUrl), from)
            } catch (e: Exception) {
                error = e.userMessage()
                stopped = true
            }
        }
    }

    /**
     * Saves the position for resuming; within the last seconds of a finished recording it clears it
     * instead, since the recording counts as watched (and a tiny final segment cannot be resumed).
     */
    private fun persistPosition(scope: CoroutineScope) {
        val pos = controller.positionSeconds
        position = pos
        val durationMs = controller.player.duration
        val nearEnd = session?.inProgress != true && durationMs != C.TIME_UNSET &&
            pos * 1000 >= durationMs - END_MARGIN_MS
        scope.launch {
            if (nearEnd) container.resume.clear(recordingId) else container.resume.save(recordingId, pos)
        }
    }

    fun pause() {
        if (session == null) return
        controller.player.pause()
        if (controller.player.playbackState != Player.STATE_ENDED) persistPosition(viewModelScope)
    }

    override fun onCleared() {
        if (session != null && controller.player.playbackState != Player.STATE_ENDED) {
            persistPosition(container.appScope)
        }
        controller.release()
    }
}
