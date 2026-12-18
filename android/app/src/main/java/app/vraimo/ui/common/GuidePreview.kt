package app.vraimo.ui.common

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.vraimo.AppContainer
import app.vraimo.data.ApiError
import app.vraimo.data.Channel
import app.vraimo.data.EpgProgramme
import app.vraimo.data.LiveInfo
import app.vraimo.data.StreamSession
import app.vraimo.data.VraimoApi
import app.vraimo.data.json
import app.vraimo.data.userMessage
import app.vraimo.player.PlaybackController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

const val RECORDING_BLOCKS_LIVE = "Live TV is unavailable while a recording is in progress"

/**
 * The guide's preview (spec CH-17, CH-20, CH-21): the selected cell, and a small live player for its channel.
 * Opening the channel it plays hands its player and viewer to the channel screen, which plays on, and going back
 * hands them back. Otherwise its viewer is parked when the preview stops (leaving the guide, the app going to the background), so the next start
 * (the channel screen, or the preview again) takes the stream over instead of restarting it.
 */
class GuidePreviewModel(private val container: AppContainer, private val api: VraimoApi, private val scope: CoroutineScope) {
    /** A programme on now, or a "No programme" cell (programme = null). */
    data class Selection(val channel: Channel, val programme: EpgProgramme?)

    private val store = container.liveStatus(api)
    /** A new player after handing this one to the channel screen (CH-21). In the app's scope, as it may outlive the guide. */
    var controller: PlaybackController by mutableStateOf(newController())
        private set

    var selection by mutableStateOf<Selection?>(null)
        private set
    /** TV: the cell the D-pad is on, whose text the preview shows without playing it (CH-20); null = none. */
    var browsing by mutableStateOf<Selection?>(null)
    /** What the preview's text describes: the focused cell while browsing, otherwise the selection. */
    val shownInfo: Selection? get() = browsing ?: selection
    /** This preview's viewer while it plays. */
    var session by mutableStateOf<StreamSession?>(null)
        private set
    var starting by mutableStateOf(false)
        private set
    /** Why the preview isn't playing (a start failure, or the stream stopped). */
    var message by mutableStateOf<String?>(null)
        private set
    /** Another device watches another channel: ask before taking over (CHD-05). */
    var busy by mutableStateOf<LiveInfo?>(null)

    /** The preview is playing its selection (not starting, not failed). */
    val playing: Boolean get() = session != null && message == null

    private var job: Job? = null
    /** False while the guide is in the background or left. */
    private var shown = true

    private fun newController(): PlaybackController =
        PlaybackController(container.app, container.http, container.appScope).also(::watch)

    private fun watch(c: PlaybackController) {
        c.onFatal = { _, reason -> if (c === controller) onFatal(reason) }
    }

    private fun onFatal(reason: String) {
        if (reason == AUDIO_CHANGED) {
            start()
        } else {
            // Playback has ended: this viewer leaves now (it may still be counted after a lost connection).
            session?.let { s -> scope.launch { runCatching { api.stopLive(s.sessionId) } } }
            session = null
            controller.stop()
            message = "Live TV stopped · $reason"
        }
    }

    fun isSelected(channelId: Int, programmeStart: String?) =
        selection?.let { it.channel.id == channelId && it.programme?.start == programmeStart } == true

    /**
     * A programme on now or a "No programme" cell was chosen. Returns true when the channel should open full
     * screen (the cell was already selected); otherwise it selects the cell, or retries a failed preview.
     */
    fun choose(channel: Channel, programme: EpgProgramme?): Boolean {
        if (!isSelected(channel.id, programme?.start)) {
            selection = Selection(channel, programme)
            start()
            return false
        }
        if (message != null) {
            start()
            return false
        }
        return true
    }

    fun start(takeover: Boolean = false) {
        val sel = selection ?: return
        if (!shown) return
        job?.cancel()
        // The old stream ends when its viewer switches channel: stop its player first, so that end isn't reported
        // as a failure (which would delete the new viewer).
        controller.stop()
        message = null
        busy = null
        starting = true
        val own = session?.sessionId
        session = null
        job = scope.launch {
            try {
                val parked = store.claimParked()
                val replaces = own ?: parked
                if (parked != null && parked != replaces) store.park(parked)
                val s = api.startLive(sel.channel.id, takeover, replaces = replaces)
                session = s
                val playlist = api.resolve(s.playlistUrl)
                controller.play(s.streamUrl?.let(api::resolve) ?: playlist, null, statusUrl = playlist)
                starting = false
                // The saved audio and subtitles (CHD-15); the server learns the tracks from the stream.
                runCatching { api.channelAudio(sel.channel.id) }.getOrNull()?.let { controller.setAudio(audioPick(it)) }
                runCatching { api.channelSubtitles(sel.channel.id) }.getOrNull()?.let { controller.setSubtitles(subtitlePick(it)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                starting = false
                val details = e.details
                message = when {
                    e.status == 409 && e.code == "live_busy" && details != null -> {
                        busy = json.decodeFromJsonElement(LiveInfo.serializer(), details)
                        "Live TV is being watched on another device"
                    }
                    e.status == 409 && e.code == "recording" -> RECORDING_BLOCKS_LIVE
                    else -> e.userMessage()
                }
            } catch (e: Exception) {
                starting = false
                message = e.userMessage()
            } finally {
                store.refresh()
            }
        }
    }

    /**
     * Opening [channelId]: when the preview plays it, its player and viewer go to the channel screen, which plays
     * on without restarting (CH-21). Otherwise the preview stops and parks its viewer, as when the guide is left.
     */
    fun open(channelId: Int) {
        val s = session
        if (s != null && !starting && message == null && selection?.channel?.id == channelId) {
            job?.cancel()
            job = null
            val playing = controller
            playing.onFatal = null
            session = null
            controller = newController()
            store.handOff(LiveHandoff(channelId, s, playing))
            pause()
            // Going back from the channel screen hands the player back here (CH-21).
            store.previewReturn = channelId
        } else {
            pause()
        }
    }

    /** Stops the player and parks its viewer: the guide was left or went to the background (CH-21). */
    fun pause() {
        shown = false
        job?.cancel()
        job = null
        starting = false
        controller.stop()
        session?.let { store.park(it.sessionId) }
        session = null
    }

    /**
     * The guide is shown again: play on with the player the channel screen hands back (CH-21), or play the
     * selection again, taking over the parked viewer.
     */
    fun resume() {
        shown = true
        store.previewReturn = null
        val sel = selection ?: return
        if (session != null || message != null) return
        val back = store.claimHandoff(sel.channel.id)
        if (back != null) adopt(back) else start()
    }

    private fun adopt(handoff: LiveHandoff) {
        job?.cancel()
        job = null
        controller.release()
        controller = handoff.controller
        watch(controller)
        session = handoff.session
        starting = false
        busy = null
    }

    fun release() {
        pause()
        store.previewReturn = null
        controller.release()
    }
}
