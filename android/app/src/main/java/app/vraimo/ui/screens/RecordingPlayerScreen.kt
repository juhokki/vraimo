package app.vraimo.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vraimo.data.Status
import app.vraimo.data.formatBytes
import app.vraimo.data.formatClock
import app.vraimo.data.formatDateTime
import app.vraimo.player.FullscreenEffect
import app.vraimo.player.PlayerSurface
import app.vraimo.ui.HideChrome
import app.vraimo.ui.common.RecordingPlayerViewModel
import app.vraimo.ui.common.vraimoViewModel
import app.vraimo.ui.components.AutoFocus
import app.vraimo.ui.components.BtnStyle
import app.vraimo.ui.components.ErrorDialog
import app.vraimo.ui.components.Muted
import app.vraimo.ui.components.PlayButton
import app.vraimo.ui.components.StatusBadge
import app.vraimo.ui.components.VButton
import app.vraimo.ui.components.VCard
import app.vraimo.ui.components.WarnText
import app.vraimo.ui.theme.LocalIsTv
import app.vraimo.ui.theme.VType
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.graphics.Color
import app.vraimo.data.Recording
import app.vraimo.ui.components.ControlButton
import app.vraimo.ui.components.TrackDialogMode
import app.vraimo.ui.components.TrackPrefsDialog
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import app.vraimo.ui.components.DialogActions
import app.vraimo.ui.components.ErrorText
import app.vraimo.ui.components.PlayerScaffold
import app.vraimo.ui.components.VDialog
import app.vraimo.ui.theme.VColors
import app.vraimo.ui.theme.VIcons

/** Port of RecordingPlayer.tsx: the full-screen player with seek controls (spec section 9). */
@Composable
fun RecordingPlayerScreen(recordingId: Int, onBack: () -> Unit) {
    val vm = vraimoViewModel { container, api -> RecordingPlayerViewModel(recordingId, container, api) }
    val recording by vm.recording.state.collectAsStateWithLifecycle()
    val reconnecting by vm.controller.reconnecting.collectAsStateWithLifecycle()
    val tv = LocalIsTv.current
    val r = recording.data
    var showDetails by remember { mutableStateOf(false) }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.pause() }

    // Only the full-screen player: no app chrome, immersive on phones; Back leaves.
    HideChrome(true)
    if (tv) BackHandler(onBack = onBack) else FullscreenEffect(true, onBack)

    val playing = vm.session != null
    val following = playing && r?.status == Status.RECORDING
    val focus = remember { FocusRequester() }
    // PLY-09: the recording's tracks; a choice exists with several audio tracks or any subtitles.
    val tracks by vm.tracks.state.collectAsStateWithLifecycle()
    val audioTracks = tracks.data?.audio.orEmpty()
    val subTracks = tracks.data?.subtitles.orEmpty()
    val hasTrackChoice = audioTracks.size > 1 || subTracks.isNotEmpty()

    PlayerScaffold(
        title = r?.title ?: "Recording",
        subtitle = r?.let { "${it.channelName} · ${formatDateTime(it.startedAt)}" + if (following) " · Still recording" else "" },
        onBack = onBack,
        controller = if (playing) vm.controller else null,
        seekable = true,
        // TV remotes: the Menu key also opens Audio & subtitles, as on the channel page.
        modifier = Modifier.onPreviewKeyEvent { e ->
            val menu = e.type == KeyEventType.KeyUp && e.key == Key.Menu && hasTrackChoice
            if (menu) vm.showTracks = true
            menu
        },
        actions = {
            if (hasTrackChoice) ControlButton(VIcons.Tune, "Audio & subtitles", { vm.showTracks = true })
            if (r != null) ControlButton(VIcons.Info, "Details", { showDetails = true })
        },
    ) {
        val resumeAt = vm.resumeAt
        when {
            playing -> {
                PlayerSurface(vm.controller, Modifier.fillMaxSize())
                if (reconnecting) ReconnectingPill(Modifier.align(Alignment.Center))
            }
            resumeAt != null -> {
                StageCard {
                    VCard {
                        Text("You were watching this recording.")
                        @OptIn(ExperimentalLayoutApi::class)
                        FlowRow(
                            Modifier.padding(top = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            VButton("Play from the beginning", { vm.start(0.0) })
                            VButton("Resume from ${formatClock(resumeAt)}", { vm.start(resumeAt) }, style = BtnStyle.Primary, focusRequester = focus)
                        }
                    }
                }
                AutoFocus(focus)
            }
            vm.stopped || vm.error != null -> {
                PlayerPreview(Modifier.fillMaxSize()) {
                    PlayButton(
                        onClick = { vm.start(vm.retryPosition) },
                        enabled = true,
                        loading = false,
                        contentDescription = "Play",
                        focusRequester = focus,
                    )
                }
                if (tv) AutoFocus(focus)
            }
            else -> Column(
                Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator(color = VColors.Primary)
                Text("Preparing playback…", color = Color.White)
            }
        }
    }

    if (showDetails && r != null) RecordingDetailsDialog(r, following) { showDetails = false }

    if (vm.showTracks && hasTrackChoice) {
        TrackPrefsDialog(
            channelName = r?.title ?: "Recording",
            mode = TrackDialogMode.Settings,
            audio = if (audioTracks.size > 1) audioTracks to (vm.audioChoice ?: audioTracks.first().index) else null,
            subtitles = if (subTracks.isNotEmpty()) subTracks to vm.subtitleChoice else null,
            onSave = { vm.applyTracks(it) },
            onClose = { vm.showTracks = false },
        )
    }

    vm.error?.let { message ->
        ErrorDialog(
            title = "Playback error",
            message = message,
            onClose = { vm.error = null },
            onRetry = { vm.start(vm.retryPosition) },
        )
    }
}

/** The recording's details, opened from the player's Details button (spec PLY-08). */
@Composable
private fun RecordingDetailsDialog(r: Recording, following: Boolean, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    VDialog(onDismiss = onClose) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(r.title, style = VType.DialogTitle, maxLines = 2, modifier = Modifier.weight(1f))
            StatusBadge(r.status)
        }
        Muted(r.channelName)
        Text("${formatDateTime(r.startedAt)} · ${formatBytes(r.sizeBytes)}")
        if (following) WarnText("Still recording — playback follows the live file.")
        if (r.retryCount > 0) WarnText("Stream reconnected ${r.retryCount}×")
        r.error?.let { ErrorText(it) }
        Muted(r.fileName, style = VType.Small, maxLines = 1)
        DialogActions { VButton("Close", onClose, focusRequester = focus) }
    }
    AutoFocus(focus)
}
