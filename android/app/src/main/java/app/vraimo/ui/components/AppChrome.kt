package app.vraimo.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vraimo.ui.common.appContainer
import app.vraimo.ui.common.liveStatusStore
import app.vraimo.ui.theme.VColors
import app.vraimo.ui.theme.VIcons
import app.vraimo.ui.theme.VShapes
import app.vraimo.ui.theme.VType

/**
 * Banners under the top of every page (spec APP-04/05): a recording in progress to watch, and live TV
 * being watched on another device to join.
 * @param currentRecordingId the recording whose player is open, if any (its banner is hidden there).
 */
@Composable
fun StatusBanners(currentRecordingId: Int?, onWatchRecording: (Int) -> Unit, onJoin: (Int) -> Unit) {
    val store = liveStatusStore()
    val status by store.status.collectAsStateWithLifecycle()
    val mine by store.myLive.collectAsStateWithLifecycle()
    val rec = status?.recording
    val live = status?.live
    // Only other devices count; this device's own player doesn't.
    val showLive = live != null && live.others > 0 && mine?.channelId != live.channelId
    val showRec = rec != null && currentRecordingId != rec.recordingId
    if (!showLive && !showRec) return

    Column(Modifier.fillMaxWidth()) {
        if (showRec && rec != null) {
            Banner(
                tone = VColors.Warn,
                icon = { RecDot() },
                text = buildAnnotatedString {
                    append("Recording ")
                    withStyle(VType.Strong.toSpanStyle()) { append(rec.title) }
                    if (rec.channelName.isNotEmpty() && rec.channelName != rec.title) {
                        withStyle(VType.Small.toSpanStyle().copy(color = VColors.Muted)) { append(" · ${rec.channelName}") }
                    }
                },
                action = "Watch recording",
                onAction = { onWatchRecording(rec.recordingId) },
            )
        }
        if (showLive && live != null) {
            Banner(
                tone = VColors.Ok,
                icon = { Icon(VIcons.Channels, null, Modifier.size(20.dp), tint = VColors.Ok) },
                text = buildAnnotatedString {
                    withStyle(VType.Strong.toSpanStyle()) { append(live.channelName) }
                    append(" is being watched on another device")
                },
                action = "Join",
                onAction = { onJoin(live.channelId) },
            )
        }
    }
}

@Composable
private fun Banner(
    tone: Color,
    icon: @Composable () -> Unit,
    text: androidx.compose.ui.text.AnnotatedString,
    action: String,
    onAction: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(tone.copy(alpha = 0.16f).compositeOver(VColors.Bg))
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            icon()
            Text(text, style = VType.Small, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            VButton(onClick = onAction, style = BtnStyle.Ghost, modifier = Modifier.clip(VShapes.Radius).background(tone)) {
                Text(action, color = Color(0xFF0E0E10), fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(tone.copy(alpha = 0.45f).compositeOver(VColors.Bg)))
    }
}

/** The current toast, bottom centre of [Box]-based shells. */
@Composable
fun ToastHost(modifier: Modifier = Modifier) {
    val toast by appContainer().toasts.current.collectAsStateWithLifecycle()
    // Keeps the text while the toast fades out.
    var message by remember { mutableStateOf("") }
    toast?.let { message = it.message }
    Box(modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.BottomCenter) {
        AnimatedVisibility(
            visible = toast != null,
            enter = fadeIn() + slideInVertically { it / 3 },
            exit = fadeOut(),
        ) {
            Row(
                Modifier
                    .widthIn(max = 420.dp)
                    .shadow(12.dp, VShapes.Radius)
                    .clip(VShapes.Radius)
                    .background(VColors.Surface2)
                    .border(1.dp, VColors.Border, VShapes.Radius)
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(VColors.Ok))
                Text(message)
            }
        }
    }
}
