package app.vraimo.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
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
import app.vraimo.player.TrackPick
import app.vraimo.player.trackPick
import app.vraimo.data.ChannelSubtitles
import app.vraimo.data.ChannelAudio
import androidx.media3.common.C
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.time.Instant
import app.vraimo.data.programmeDefaults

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

    /** The category last opened; TV puts focus back on it when returning to the list, and
     *  the guide beside the list shows it (CH-06). */
    var lastCategory by mutableStateOf<String?>(null)
        private set

    /** The category the guide shows: the selected one, or on small screens and TV while the list shows, the
     *  one last opened, which stays beside the list (CH-06). */
    private val shownCategory get() = category.value ?: lastCategory
    val channels = Resource(viewModelScope) { shownCategory?.let { api.channels(it) } }
    val epg = EpgLoader(viewModelScope, api)
    /** The guide's selection and preview (CH-20). */
    val preview = GuidePreviewModel(container, api, viewModelScope)

    /** Local copy of the favorites so toggling is instant (CH-04); null until the server answered. */
    var favIds by mutableStateOf<Set<String>?>(null)
        private set
    var favError by mutableStateOf<String?>(null)
        private set

    var favoritesOpen by mutableStateOf(container.device.favoritesOpen)
        private set
    var allOpen by mutableStateOf(container.device.allCategoriesOpen)
        private set

    init {
        viewModelScope.launch { category.map { shownCategory }.distinctUntilChanged().drop(1).collect { channels.reload() } }
        viewModelScope.launch {
            favorites.state.collect { state -> state.data?.let { favIds = it.toSet() } }
        }
    }

    /** The drawer reset (LocalChannelsReset) already handled, so coming back from a channel keeps the guide open. */
    var handledReset = 0

    /** TV: the app opened on a category once (APP-01); later visits keep what the user chose. */
    var autoOpened = false

    fun select(id: String, from: CategorySection) {
        section = from
        // Another category keeps the selection and the preview playing (CH-20).
        lastCategory = id
        category.value = id
    }

    /** TV app start (APP-01): pick a category in the list and show its guide beside it, without opening it. */
    fun showBeside(id: String, from: CategorySection) {
        section = from
        lastCategory = id
        viewModelScope.launch { channels.reload() }
    }

    fun clearSelection() {
        category.value = null
    }

    override fun onCleared() {
        preview.release()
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
}

/** Reason the server gives when a recording takes the provider connection (server live.ts RECORDING_STARTED). */
const val RECORDING_STARTED = "Stopped: a recording started"

/** Reason the server gives when the shared stream restarts because the channel's audio tracks changed (CHD-12). */
const val AUDIO_CHANGED = "Audio track changed"

/** The channel's saved audio as the player looks it up among the stream's renditions. */
internal fun audioPick(saved: ChannelAudio): TrackPick? =
    saved.tracks?.let { trackPick(it, saved.selected, { t -> t.index }, { t -> t.language }) }

/** The channel's saved subtitles as the player looks them up among the stream's subtitle tracks. */
internal fun subtitlePick(saved: ChannelSubtitles): TrackPick? =
    saved.tracks?.let { trackPick(it, saved.selected, { t -> t.index }, { t -> t.language }) }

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
    /** Opened from the guide's preview of this channel: its player and viewer play on here (CH-21, CHD-03). */
    private val handoff = store.claimHandoff(channelId)

    /**
     * This screen's player, or the guide preview's when it handed its playing one over (CH-21). In the app's
     * scope, as it may go back to the preview when this screen is left.
     */
    var controller by mutableStateOf(handoff?.controller ?: newController())
        private set

    private fun newController() = PlaybackController(container.app, container.http, container.appScope)

    var live by mutableStateOf<StreamSession?>(null)
        private set
    var liveError by mutableStateOf<String?>(null)
    /** Live playback ended for good (server reason, or reconnecting gave up): the last frame stays on
     *  screen behind a notice with "Try again" (spec CHD-13). */
    var streamFailure by mutableStateOf<String?>(null)
        private set
    var startingLive by mutableStateOf(false)
        private set
    /** Paused live TV (spec CHD-19): this viewer has left the server; the last frame stays until Play. */
    var livePaused by mutableStateOf(false)
        private set
    var recordDefaults by mutableStateOf<ScheduleDefaults?>(null)
    /** Another device is watching another channel: ask before taking over (spec CHD-05). */
    var busy by mutableStateOf<LiveInfo?>(null)
    /** Live TV here was stopped by a recording on another channel: show a notice, not an error (CHD-11). */
    var stoppedByRecording by mutableStateOf(false)
        private set
    /** Same-channel takeover: the screen opens this recording's player (CHD-11). */
    var switchToRecording by mutableStateOf<Int?>(null)
    var trackDialog by mutableStateOf<TrackDialogMode?>(null)
    /** Autoplay runs once per visit, not again after returning to this screen (CHD-03). State: the screen
     *  shows full-screen "Starting…" until autoplay has decided. */
    var autoplayHandled by mutableStateOf(false)
    /** The first-time track question is asked once per visit (CHD-17). */
    var tracksPrompted = false

    /** This device's last viewer id; sent as "replaces" so it never blocks itself (CHD-04). */
    private var lastViewerId: String? = null

    init {
        controller.onFatal = ::onFatal
        handoff?.let { h ->
            live = h.session
            store.myLive.value = MyLive(h.session.sessionId, channelId)
            // The collectors below apply later track changes; the preview already plays the saved ones.
        }
        // CHD-15: the player plays the channel's saved audio and subtitles; it switches at once when they change.
        viewModelScope.launch {
            subtitles.state.map { it.data?.let(::subtitlePick) }.distinctUntilChanged().collect { controller.setSubtitles(it) }
        }
        viewModelScope.launch {
            audio.state.map { it.data?.let(::audioPick) }.distinctUntilChanged().collect { controller.setAudio(it) }
        }
        // The takeover notice is about that recording only: clear it when the recording ends.
        viewModelScope.launch {
            store.status.map { it?.recordingActive == true }.distinctUntilChanged().collect { active ->
                if (!active) stoppedByRecording = false
            }
        }
    }

    private fun onFatal(@Suppress("UNUSED_PARAMETER") status: Int?, message: String) {
        val session = live
        session?.let { lastViewerId = it.sessionId }
        endLive()
        when (message) {
            // Someone changed the channel's audio and the server restarted the stream: rejoin silently.
            AUDIO_CHANGED -> {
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

    fun watchLive(takeover: Boolean = false) {
        if (startingLive) return
        startingLive = true
        liveError = null
        viewModelScope.launch {
            try {
                // A parked viewer (the guide's preview, or this screen before) is taken over too (CHD-04).
                val parked = store.claimParked()
                val replaces = live?.sessionId ?: lastViewerId ?: parked
                if (parked != null && parked != replaces) store.park(parked)
                val session = api.startLive(channelId, takeover, replaces = replaces)
                lastViewerId = null
                stoppedByRecording = false
                streamFailure = null
                livePaused = false
                live = session
                store.myLive.value = MyLive(session.sessionId, channelId)
                // The MPEG-TS stream starts at its next keyframe; stop reasons come from the playlist (CHD-04, CHD-13).
                val playlist = api.resolve(session.playlistUrl)
                controller.play(session.streamUrl?.let(api::resolve) ?: playlist, null, statusUrl = playlist)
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

    /** CHD-19: pausing releases the stream. Only this viewer leaves; the server stops it if nobody else watches. */
    fun pauseLive() {
        val session = live ?: return
        lastViewerId = session.sessionId
        endLive()
        livePaused = true
        controller.freeze()
        container.appScope.launch { runCatching { api.stopLive(session.sessionId) } }
        store.refresh()
    }

    /**
     * Play after a pause: the same checks as the play button. A recording that started meanwhile blocks
     * live TV (the screen then shows why); otherwise start normally, which asks before taking over another
     * channel and reports errors.
     */
    fun resumeLive() {
        if (startingLive || resuming) return
        resuming = true
        viewModelScope.launch {
            try {
                if (store.reload()?.recordingActive == true) {
                    livePaused = false
                    controller.stop()
                } else {
                    watchLive()
                }
            } finally {
                resuming = false
            }
        }
    }

    /** Checking the live status before restarting paused live TV. */
    var resuming by mutableStateOf(false)
        private set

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

    /**
     * Back: going back to the guide's preview of this channel hands it the playing player and viewer, so the video
     * plays on there (CH-21, CHD-07); otherwise the live session ends as in [stopLive].
     */
    fun leave() {
        val session = live
        if (session == null || store.previewReturn != channelId || controller.reconnecting.value) {
            stopLive()
            return
        }
        val playing = controller
        playing.onFatal = null
        controller = newController().also { it.onFatal = ::onFatal }
        endLive()
        store.handOff(LiveHandoff(channelId, session, playing))
    }

    /** Ends the live session (screen left, app backgrounded or player closed on TV). */
    fun stopLive() {
        if (streamFailure != null || livePaused) {
            streamFailure = null
            livePaused = false
            controller.stop()
        }
        val session = live ?: return
        lastViewerId = session.sessionId
        endLive()
        controller.stop()
        // Parked: the guide's preview (or this screen when it comes back) takes the stream over (CHD-07).
        store.park(session.sessionId)
    }

    /** Record dialog for the programme on now, or a manual hour when there's no guide data. */
    fun recordNow(name: String, onNow: EpgProgramme?) {
        recordDefaults = onNow?.let { programmeDefaults(it) } ?: ScheduleDefaults(name, Instant.now(), 60)
    }

    /**
     * Saves the Audio & subtitles choice (one request); throws to keep the dialog open with the error. The player
     * switches as soon as the saved choice is reloaded; the stream carries every track, so nothing restarts.
     */
    suspend fun saveTracks(choice: TrackChoice) {
        api.setChannelTracks(channelId, choice)
        audio.reload()
        subtitles.reload()
        trackDialog = null
        container.toasts.show("Audio and subtitle preferences saved")
    }

    override fun onCleared() {
        stopLive()
        controller.release()
    }
}

/** Schedules.tsx */
class SchedulesViewModel(val api: VraimoApi) : ViewModel() {
    val schedules = Resource(viewModelScope, 10_000) { api.schedules() }
    /** Removed on the server: left out of the list at once, even if a reload that started earlier still has them. */
    val gone = mutableStateSetOf<Int>()
}

/** Recordings.tsx */
class RecordingsViewModel(val api: VraimoApi) : ViewModel() {
    val recordings = Resource(viewModelScope, 10_000) { api.recordings() }
    /** Removed on the server: left out of the list at once, even if a reload that started earlier still has them. */
    val gone = mutableStateSetOf<Int>()
    /** Loads and polls only while the storage dialog collects it (spec REC-06). */
    val storage = Resource(viewModelScope, 10_000) { api.recordingStorage() }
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

    /** PLY-09: the recording's audio and subtitle tracks. They're chosen on this device, for this playback. */
    val tracks = Resource(viewModelScope) { api.recordingTracks(recordingId) }
    /** Chosen audio track (null = the stream's default, its first) and subtitles (null = off). */
    var audioChoice by mutableStateOf<Int?>(null)
        private set
    var subtitleChoice by mutableStateOf<Int?>(null)
        private set
    var showTracks by mutableStateOf(false)

    /** Applies the settings dialog's choice in the player at once; nothing is saved on the server. */
    fun applyTracks(choice: TrackChoice) {
        val t = tracks.state.value.data ?: return
        choice.audio?.let { index ->
            audioChoice = index
            controller.setAudio(trackPick(t.audio, index, { it.index }, { it.language }))
        }
        if (choice.subtitlesOffered) {
            subtitleChoice = choice.subtitles
            controller.setSubtitles(trackPick(t.subtitles, choice.subtitles, { it.index }, { it.language }))
        }
        showTracks = false
    }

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
