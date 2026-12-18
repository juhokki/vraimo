package app.vraimo.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.vraimo.AppContainer
import app.vraimo.VraimoApp
import app.vraimo.data.LiveStatus
import app.vraimo.data.StreamSession
import app.vraimo.data.VraimoApi
import app.vraimo.player.PlaybackController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

private const val LIVE_STATUS_POLL_MS = 5_000L
private const val TOAST_MS = 2_500L
private const val PARK_MS = 3_000L

/** The live stream this device is playing (viewerId = sessionId from startLive). */
data class MyLive(val viewerId: String, val channelId: Int)

/** A playing player and its viewer, on their way between the guide's preview and the channel screen (spec CH-21). */
class LiveHandoff(val channelId: Int, val session: StreamSession, val controller: PlaybackController)

/**
 * Who is recording and who is watching live TV, shared by every screen (spec APP-03).
 * Lives in the [AppContainer] so ViewModels and the shell see the same state.
 */
class LiveStatusStore(val api: VraimoApi, private val scope: CoroutineScope) {
    private val _status = MutableStateFlow<LiveStatus?>(null)
    val status: StateFlow<LiveStatus?> = _status.asStateFlow()

    /** Set while this device plays live TV, so the "watched on another device" banner skips it. */
    val myLive = MutableStateFlow<MyLive?>(null)

    /** Fetches the status now; returns null when the server can't be reached. */
    suspend fun reload(): LiveStatus? = try {
        api.liveStatus().also { _status.value = it }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    fun refresh() {
        scope.launch { reload() }
    }

    /**
     * A viewer whose screen stopped showing live TV (the guide's preview, the channel screen). It is removed a few
     * seconds later unless the next live start takes it over as `replaces`, so moving between the preview and
     * the channel screen keeps the stream running (spec: server rules, parked viewer).
     */
    private var parked: Pair<String, Job>? = null

    fun park(viewerId: String) {
        parked?.let { (id, job) ->
            job.cancel()
            if (id != viewerId) scope.launch { runCatching { api.stopLive(id) } }
        }
        parked = viewerId to scope.launch {
            delay(PARK_MS)
            parked = null
            runCatching { api.stopLive(viewerId) }
        }
    }

    /** A handed-over player nobody has taken yet; stopped (and its viewer removed) after [PARK_MS]. */
    private var handoff: Pair<LiveHandoff, Job>? = null

    /**
     * The channel the guide's preview plays again when it is shown again (set while it is hidden); the channel
     * screen hands its player back to it when going back there (CH-21).
     */
    var previewReturn: Int? = null

    /** The guide's preview hands its playing player to the channel screen it opens, or that screen back (CH-21). */
    fun handOff(value: LiveHandoff) {
        handoff?.let { (old, job) ->
            job.cancel()
            drop(old)
        }
        handoff = value to scope.launch {
            delay(PARK_MS)
            handoff = null
            drop(value)
        }
    }

    /** Takes the handed-over player when it plays [channelId]; one for another channel is let go. */
    fun claimHandoff(channelId: Int): LiveHandoff? {
        val (value, job) = handoff ?: return null
        job.cancel()
        handoff = null
        if (value.channelId == channelId) return value
        // Its viewer is parked, so the next start still replaces it instead of counting as another device.
        value.controller.release()
        park(value.session.sessionId)
        return null
    }

    private fun drop(value: LiveHandoff) {
        value.controller.release()
        scope.launch { runCatching { api.stopLive(value.session.sessionId) } }
    }

    /** Takes the parked viewer, if any, to pass as `replaces`. */
    fun claimParked(): String? {
        val (id, job) = parked ?: return null
        job.cancel()
        parked = null
        return id
    }
}

/** Short confirmations after an action (spec APP-06): one at a time, a new one replaces the current. */
class ToastState(private val scope: CoroutineScope) {
    data class Toast(val message: String, val id: Long)

    private val _current = MutableStateFlow<Toast?>(null)
    val current: StateFlow<Toast?> = _current.asStateFlow()
    private var nextId = 0L

    fun show(message: String) {
        val toast = Toast(message, nextId++)
        _current.value = toast
        scope.launch {
            delay(TOAST_MS)
            if (_current.value?.id == toast.id) _current.value = null
        }
    }
}

@Composable
fun appContainer(): AppContainer = (LocalContext.current.applicationContext as VraimoApp).container

@Composable
fun liveStatusStore(): LiveStatusStore = appContainer().liveStatus(LocalApi.current)

/** Shows a toast: `val toast = rememberToast(); toast("Saved")`. */
@Composable
fun rememberToast(): (String) -> Unit {
    val toasts = appContainer().toasts
    return toasts::show
}

/** Polls the live status every 5 s while the app is visible. Call once, from the shell. */
@Composable
fun PollLiveStatus(store: LiveStatusStore) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(store, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                store.reload()
                delay(LIVE_STATUS_POLL_MS)
            }
        }
    }
}
