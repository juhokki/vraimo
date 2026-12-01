package app.vraimo.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import app.vraimo.ui.LocalScreenPadding
import app.vraimo.ui.common.RecordingPlayerViewModel
import app.vraimo.ui.common.vraimoViewModel
import app.vraimo.ui.components.AutoFocus
import app.vraimo.ui.components.BtnStyle
import app.vraimo.ui.components.CenterMessage
import app.vraimo.ui.components.ErrorDialog
import app.vraimo.ui.components.Muted
import app.vraimo.ui.components.PlayButton
import app.vraimo.ui.components.StatusBadge
import app.vraimo.ui.components.VButton
import app.vraimo.ui.components.VCard
import app.vraimo.ui.components.WarnText
import app.vraimo.ui.theme.LocalIsTv
import app.vraimo.ui.theme.VShapes
import app.vraimo.ui.theme.VType

/** Port of RecordingPlayer.tsx. */
@Composable
fun RecordingPlayerScreen(recordingId: Int, onBack: () -> Unit) {
    val vm = vraimoViewModel { container, api -> RecordingPlayerViewModel(recordingId, container, api) }
    val recording by vm.recording.state.collectAsStateWithLifecycle()
    val tv = LocalIsTv.current
    val r = recording.data

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.pause() }

    val playing = vm.session != null
    var fullscreen by remember { mutableStateOf(false) }
    LaunchedEffect(playing) { if (!playing) fullscreen = false }
    // On TV the video always fills the screen; Back leaves the player.
    val videoFullscreen = playing && (tv || fullscreen)
    HideChrome(videoFullscreen)
    if (!tv) FullscreenEffect(videoFullscreen) { fullscreen = false }
    if (tv) BackHandler(playing) { onBack() }

    if (videoFullscreen) {
        PlayerSurface(
            vm.controller,
            Modifier.fillMaxSize(),
            fullscreen = true,
            onFullscreenChange = if (tv) null else { on -> fullscreen = on },
            requestFocus = tv,
        )
    } else {
        val focus = remember { FocusRequester() }
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(LocalScreenPadding.current)
                .then(if (tv) Modifier.widthIn(max = 900.dp) else Modifier),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            DetailHeader(r?.title ?: "Recording", onBack)

            val resumeAt = vm.resumeAt
            when {
                playing -> PlayerSurface(
                    vm.controller,
                    Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(VShapes.Radius),
                    fullscreen = false,
                    onFullscreenChange = { on -> fullscreen = on },
                )
                resumeAt != null -> {
                    VCard(Modifier.fillMaxWidth()) {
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
                    AutoFocus(focus)
                }
                vm.stopped || vm.error != null -> {
                    PlayerPreview {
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
                else -> CenterMessage("Preparing playback…")
            }

            r?.let {
                VCard(Modifier.fillMaxWidth()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(it.title, style = VType.Strong, maxLines = 1, modifier = Modifier.weight(1f))
                        StatusBadge(it.status)
                    }
                    Muted(it.channelName)
                    Text("${formatDateTime(it.startedAt)} · ${formatBytes(it.sizeBytes)}")
                    if (vm.session?.inProgress == true && it.status == Status.RECORDING) WarnText("Still recording — playback follows the live file.")
                    if (it.retryCount > 0) WarnText("Stream reconnected ${it.retryCount}×")
                    Muted(it.fileName, style = VType.Small, maxLines = 1)
                }
            }
        }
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
