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
import app.vraimo.data.ApiError
import app.vraimo.data.LiveInfo
import app.vraimo.data.EpgProgramme
import app.vraimo.data.ScheduleDefaults
import app.vraimo.data.TrackChoice
import app.vraimo.ui.components.TrackDialogMode
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import app.vraimo.data.json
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

/** Category list section a category was picked from (spec CH-01, CH-08). */
enum class CategorySection { Favorites, All }

/** Channels.tsx: categories with favorites, and the programme guide of the selected category. */
class ChannelsViewModel(private val container: AppContainer, private val api: VraimoApi) : ViewModel() {
    val categories = Resource(viewModelScope) { api.categories() }
    val favorites = Resource(viewModelScope) { api.favoriteCategories() }

    /** Selected category; null = none (small screens show the category list). */
    val category = MutableStateFlow<String?>(null)
    /** Where the selected category was picked, so returning scrolls to that entry. */
    var section by mutableStateOf(CategorySection.Favorites)

    val channels = Resource(viewModelScope) { category.value?.let { api.channels(it) } }
    val epg = EpgLoader(viewModelScope, api)

    /** Local copy of the favorites so toggling is instant (CH-04); null until the server answered. */
    var favIds by mutableStateOf<Set<String>?>(null)
        private set
    var favError by mutableStateOf<String?>(null)
        private set
    var refreshing by mutableStateOf(false)
        private set

    var favoritesOpen by mutableStateOf(container.device.favoritesOpen)
        private set
    var allOpen by mutableStateOf(container.device.allCategoriesOpen)
        private set

    init {
        viewModelScope.launch { category.drop(1).collect { channels.reload() } }
        viewModelScope.launch {
            favorites.state.collect { state -> state.data?.let { favIds = it.toSet() } }
        }
    }

    /** The category last opened; TV puts focus back on it when returning to the list. */
    var lastCategory by mutableStateOf<String?>(null)
        private set

    fun select(id: String, from: CategorySection) {
        section = from
        category.value = id
        lastCategory = id
    }

    fun clearSelection() {
        category.value = null
    }

    fun toggleSection(which: CategorySection) {
        when (which) {
            CategorySection.Favorites -> {
                favoritesOpen = !favoritesOpen
                container.device.favoritesOpen = favoritesOpen
            }
            CategorySection.All -> {
                allOpen = !allOpen
                container.device.allCategoriesOpen = allOpen
            }
        }
    }

    fun toggleFavorite(id: String) {
        val current = favIds ?: emptySet()
        val wasFavorite = id in current
        favIds = if (wasFavorite) current - id else current + id
        favError = null
        viewModelScope.launch {
            try {
                if (wasFavorite) api.removeFavoriteCategory(id) else api.addFavoriteCategory(id)
            } catch (e: Exception) {
                favIds = favIds?.let { if (wasFavorite) it + id else it - id }
                favError = "Could not update favorites: ${e.userMessage()}"
            }
        }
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

/** Reason the server gives when a recording takes the provider connection (server live.ts RECORDING_STARTED). */
const val RECORDING_STARTED = "Stopped: a recording started"

/** Reasons the server gives when the shared stream restarts with other tracks; players rejoin. */
val TRACKS_CHANGED = setOf("Audio track changed", "Subtitles changed")

/** ChannelDetail.tsx */
class ChannelDetailViewModel(
    val channelId: Int,
    private val container: AppContainer,
    private val api: VraimoApi,
) : ViewModel() {
    val store = container.liveStatus(api)
    val channel = Resource(viewModelScope) { api.channel(channelId) }
    val epg = Resource(viewModelScope) { api.epg(channelId) }
    val audio = Resource(viewModelScope) { api.channelAudio(channelId) }
    val subtitles = Resource(viewModelScope) { api.channelSubtitles(channelId) }
    val controller = PlaybackController(container.app, container.http, viewModelScope)

    var live by mutableStateOf<StreamSession?>(null)
        private set
    var liveError by mutableStateOf<String?>(null)
    /** Live playback ended for good (server reason, or reconnecting gave up): the last frame stays on
     *  screen behind a notice with "Try again" (spec CHD-13). */
    var streamFailure by mutableStateOf<String?>(null)
        private set
    var startingLive by mutableStateOf(false)
        private set
    var recordDefaults by mutableStateOf<ScheduleDefaults?>(null)
    /** Another device is watching another channel: ask before taking over (spec CHD-05). */
    var busy by mutableStateOf<LiveInfo?>(null)
    /** Live TV here was stopped by a recording on another channel: show a notice, not an error (CHD-11). */
    var stoppedByRecording by mutableStateOf(false)
        private set
    /** Same-channel takeover: the screen opens this recording's player (CHD-11). */
    var switchToRecording by mutableStateOf<Int?>(null)
    var selectedProgramme by mutableStateOf<EpgProgramme?>(null)
    var trackDialog by mutableStateOf<TrackDialogMode?>(null)
    /** Autoplay runs once per visit, not again after returning to this screen (CHD-03). State: the screen
     *  shows full-screen "Starting…" until autoplay has decided. */
    var autoplayHandled by mutableStateOf(false)
    /** The first-time track question is asked once per visit (CHD-17). */
    var tracksPrompted = false

    /** This device's last viewer id; sent as "replaces" so it never blocks itself (CHD-04). */
    private var lastViewerId: String? = null

    init {
        controller.onFatal = { _, message ->
            val session = live
            session?.let { lastViewerId = it.sessionId }
            endLive()
            when (message) {
                // Someone changed the channel's tracks and the server restarted the stream: rejoin silently.
                in TRACKS_CHANGED -> {
                    audio.refresh()
                    subtitles.refresh()
                    watchLive()
                }
                RECORDING_STARTED -> {
                    controller.stop()
                    followRecording()
                }
                else -> {
                    // A notice over the last frame instead of a dialog. This viewer leaves the server (it
                    // may still be counted after a lost connection); "Try again" starts a new one.
                    streamFailure = message
                    session?.let { container.appScope.launch { runCatching { api.stopLive(it.sessionId) } } }
                    store.refresh()
                }
            }
        }
        // The takeover notice is about that recording only: clear it when the recording ends.
        viewModelScope.launch {
            store.status.map { it?.recordingActive == true }.distinctUntilChanged().collect { active ->
                if (!active) stoppedByRecording = false
            }
        }
    }

    fun watchLive(takeover: Boolean = false) {
        if (startingLive) return
        startingLive = true
        liveError = null
        viewModelScope.launch {
            try {
                val session = api.startLive(channelId, takeover, replaces = live?.sessionId ?: lastViewerId)
                lastViewerId = null
                stoppedByRecording = false
                streamFailure = null
                live = session
                store.myLive.value = MyLive(session.sessionId, channelId)
                controller.play(api.resolve(session.playlistUrl), null)
                // The server learns the channel's tracks from the stream.
                audio.refresh()
                subtitles.refresh()
            } catch (e: ApiError) {
                val details = e.details
                if (e.status == 409 && e.code == "live_busy" && details != null) {
                    busy = json.decodeFromJsonElement(LiveInfo.serializer(), details)
                } else {
                    liveError = e.userMessage()
                }
            } catch (e: Exception) {
                liveError = e.userMessage()
            } finally {
                startingLive = false
                store.refresh()
            }
        }
    }

    /** A recording took the connection: same channel → its player; another channel → the notice. */
    private fun followRecording() {
        viewModelScope.launch {
            val rec = store.reload()?.recording
            if (rec != null && rec.channelId == channelId) {
                container.toasts.show("Recording \"${rec.title}\" started — switched to the recording")
                switchToRecording = rec.recordingId
            } else {
                stoppedByRecording = true
            }
        }
    }

    private fun endLive() {
        live = null
        if (store.myLive.value?.channelId == channelId) store.myLive.value = null
    }

    /** Ends the live session (screen left, app backgrounded or player closed on TV). */
    fun stopLive() {
        if (streamFailure != null) {
            streamFailure = null
            controller.stop()
        }
        val session = live ?: return
        lastViewerId = session.sessionId
        endLive()
        controller.stop()
        container.appScope.launch { runCatching { api.stopLive(session.sessionId) } }
    }

    fun recordNow(name: String) {
        recordDefaults = ScheduleDefaults(name, Instant.now(), 60)
    }

    /** Saves the Audio & subtitles choice (one request); throws to keep the dialog open with the error. */
    suspend fun saveTracks(choice: TrackChoice) {
        val audioChanged = choice.audio != null && choice.audio != audio.state.value.data?.selected
        val subsChanged = choice.subtitlesOffered && choice.subtitles != subtitles.state.value.data?.selected
        api.setChannelTracks(channelId, choice)
        audio.reload()
        subtitles.reload()
        trackDialog = null
        container.toasts.show("Audio and subtitle preferences saved")
        // The server restarted the shared stream only if something differs from what is playing; follow it.
        if (live != null && (audioChanged || subsChanged)) {
            live?.let { lastViewerId = it.sessionId }
            controller.stop()
            endLive()
            watchLive()
        }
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

// Automatic restarts in a row (spec PLY-07); the count resets once a session has played this far past its start.
private const val MAX_AUTO_RESTARTS = 3
private const val RESTART_RESET_SECONDS = 10.0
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
    /** Where the current playback session started. */
    private var startedFrom = 0.0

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
                if (session != null && controller.player.isPlaying) {
                    persistPosition(viewModelScope)
                    if (controller.positionSeconds - startedFrom >= RESTART_RESET_SECONDS) restarts = 0
                }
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
        startedFrom = from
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
