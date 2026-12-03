package app.vraimo.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vraimo.data.ActiveRecording
import app.vraimo.data.EpgProgramme
import app.vraimo.data.Recording
import app.vraimo.data.formatBytes
import app.vraimo.data.formatDay
import app.vraimo.data.formatTime
import app.vraimo.data.progressFraction
import app.vraimo.ui.common.LocalApi
import app.vraimo.ui.common.rememberToast
import app.vraimo.ui.components.BtnStyle
import app.vraimo.ui.components.ConfirmDialog
import app.vraimo.ui.components.DialogSummary
import app.vraimo.ui.components.IconButtonV
import app.vraimo.ui.components.Muted
import app.vraimo.ui.components.PageTitle
import app.vraimo.ui.components.Pill
import app.vraimo.ui.components.ProgressBar
import app.vraimo.ui.components.RecDot
import app.vraimo.ui.components.VButton
import app.vraimo.ui.components.VCard
import app.vraimo.ui.components.rememberNow
import app.vraimo.ui.theme.LocalIsTv
import app.vraimo.ui.theme.VColors
import app.vraimo.ui.theme.VIcons
import app.vraimo.ui.theme.VShapes
import app.vraimo.ui.theme.VType
import kotlinx.coroutines.delay
import java.time.Instant

/** .detail-head: back link (phones only; TV uses the Back key), title and an optional action. */
@Composable
fun DetailHeader(
    title: String,
    onBack: () -> Unit,
    leading: (@Composable () -> Unit)? = null,
    action: (@Composable () -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!LocalIsTv.current) IconButtonV(VIcons.Back, "Back", onBack, style = BtnStyle.Ghost, tint = VColors.Primary)
        leading?.invoke()
        PageTitle(title, Modifier.weight(1f))
        action?.invoke()
    }
}

/** .player.player-preview: 16:9 box with a radial backdrop. */
@Composable
fun PlayerPreview(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(
        modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .clip(VShapes.Radius)
            .background(Brush.radialGradient(0f to VColors.Surface2, 0.75f to Color.Black, 1f to Color.Black)),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

/**
 * EpgList.tsx as LazyColumn items, grouped by day. Each programme is selectable as a whole and opens its
 * details (spec CHD-19/20); recording goes through that dialog.
 */
fun LazyListScope.epgItems(programmes: List<EpgProgramme>, now: Instant, onSelect: (EpgProgramme) -> Unit) {
    var lastDay = ""
    val withDays = programmes.map { p ->
        val day = formatDay(p.start)
        val show = day != lastDay
        lastDay = day
        Triple(p, if (show) day else null, p.isOn(now))
    }
    items(withDays, key = { (p, _, _) -> "${p.start}-${p.title}" }) { (p, day, isNow) ->
        Column {
            day?.let { Muted(it, style = VType.Label, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)) }
            VCard(Modifier.fillMaxWidth(), highlighted = isNow, onClick = { onSelect(p) }) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Muted("${formatTime(p.start)} – ${formatTime(p.end)}", style = VType.Small)
                            if (isNow) Pill("Now", VColors.Primary, VColors.PrimaryText)
                        }
                        Text(p.title, style = VType.Strong)
                        if (p.description.isNotBlank()) Muted(p.description, style = VType.Small, maxLines = 2)
                        if (isNow) ProgressBar(progressFraction(p.start, p.end, now), Modifier.padding(top = 4.dp))
                    }
                    Icon(VIcons.Chevron, null, Modifier.size(20.dp).alpha(0.6f), tint = VColors.Text)
                }
            }
        }
    }
}

/** RecordingInfo.tsx: shown instead of the live player while this channel records. */
@Composable
fun RecordingInfoCard(rec: ActiveRecording, onWatch: () -> Unit, onStopped: () -> Unit) {
    val api = LocalApi.current
    val now = rememberNow(10_000)
    val details by produceState<Recording?>(null, rec.recordingId) {
        while (true) {
            value = runCatching { api.recording(rec.recordingId) }.getOrNull() ?: value
            delay(10_000)
        }
    }
    var confirmStop by remember { mutableStateOf(false) }
    val toast = rememberToast()

    VCard(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                RecDot()
                Text("Recording now", color = VColors.Danger, style = VType.Strong)
            }
            Muted("${formatTime(rec.startTime)} – ${formatTime(rec.endTime)}", style = VType.Small)
        }
        Text(rec.title, style = VType.Strong, maxLines = 1, overflow = TextOverflow.Ellipsis)
        ProgressBar(progressFraction(rec.startTime, rec.endTime, now))
        details?.let { r ->
            Row {
                Muted("${formatBytes(r.sizeBytes)} recorded", style = VType.Small)
                if (r.retryCount > 0) Text(" · stream reconnected ${r.retryCount}×", color = VColors.Warn, style = VType.Small)
            }
        }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VButton("Watch", onWatch, style = BtnStyle.Primary)
            VButton("Stop", { confirmStop = true }, style = BtnStyle.Danger)
        }
    }

    if (confirmStop) {
        ConfirmDialog(
            title = "Stop recording?",
            confirmLabel = "Stop recording",
            onDismiss = { confirmStop = false },
            onConfirm = {
                api.deleteSchedule(rec.scheduleId)
                toast("Recording stopped")
                confirmStop = false
                onStopped()
            },
        ) {
            DialogSummary(rec.title, small = "${formatTime(rec.startTime)} – ${formatTime(rec.endTime)}")
            Muted("The recording stops now. The part recorded so far is kept in Recordings.")
        }
    }
}
