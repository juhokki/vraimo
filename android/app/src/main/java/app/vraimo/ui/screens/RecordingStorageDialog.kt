package app.vraimo.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vraimo.data.RecordingStorage
import app.vraimo.data.formatBytes
import app.vraimo.data.formatDuration
import app.vraimo.ui.common.Resource
import app.vraimo.ui.components.AutoFocus
import app.vraimo.ui.components.CenterMessage
import app.vraimo.ui.components.DialogActions
import app.vraimo.ui.components.ErrorText
import app.vraimo.ui.components.Muted
import app.vraimo.ui.components.VButton
import app.vraimo.ui.components.VDialog
import app.vraimo.ui.theme.VColors
import app.vraimo.ui.theme.VType
import kotlin.math.floor
import kotlin.math.roundToInt

private fun hours(h: Double): String =
    if (h >= 1) formatDuration(floor(h).toInt() * 60) else formatDuration((h * 60).roundToInt())

/** Port of RecordingStorageDialog.tsx: disk space and recording totals (spec REC-06). */
@Composable
fun RecordingStorageDialog(resource: Resource<RecordingStorage>, onClose: () -> Unit) {
    val state by resource.state.collectAsStateWithLifecycle()
    val focus = remember { FocusRequester() }
    VDialog(onDismiss = onClose) {
        Text("Storage", style = VType.DialogTitle)
        state.error?.let { ErrorText(it) }
        if (state.loading && state.data == null) CenterMessage("Loading…")
        state.data?.let { s ->
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) { StorageBody(s) }
        }
        DialogActions { VButton("Close", onClose, focusRequester = focus) }
    }
    AutoFocus(focus)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StorageBody(s: RecordingStorage) {
    val disk = s.disk
    if (disk != null) {
        val used = (disk.totalBytes - disk.freeBytes).coerceAtLeast(0)
        val recPart = minOf(s.recordings.totalBytes, used)
        val otherPart = used - recPart
        val otherColor = VColors.Muted.copy(alpha = 0.6f)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(VColors.Surface2),
            ) {
                Segment(recPart, VColors.Primary)
                Segment(otherPart, otherColor)
                Segment(disk.freeBytes, Color.Transparent)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Legend(VColors.Primary, "Recordings ${formatBytes(s.recordings.totalBytes)}")
                Legend(otherColor, "Other ${formatBytes(otherPart)}")
                Legend(VColors.Surface2, "Free ${formatBytes(disk.freeBytes)}", outlined = true)
            }
            Muted("${formatBytes(disk.freeBytes)} free of ${formatBytes(disk.totalBytes)}", style = VType.Small)
        }
    } else {
        Muted("Disk space is not available.", style = VType.Small)
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val t = s.recordings
        InfoRow("Recordings") {
            Text(t.count.toString())
            if (t.count > 0) {
                val parts = listOfNotNull(
                    "${t.completed} completed",
                    if (t.failed > 0) "${t.failed} failed" else null,
                    if (t.inProgress > 0) "${t.inProgress} in progress" else null,
                )
                Muted(" (${parts.joinToString(" · ")})")
            }
        }
        InfoRow("Total size") { Text(formatBytes(t.totalBytes)) }
        InfoRow("Total length") { Text(formatDuration((t.totalSeconds / 60.0).roundToInt())) }
        s.bytesPerHour?.let { rate ->
            InfoRow("Average size") { Text("${formatBytes(rate)} per hour") }
            if (disk != null && rate > 0) {
                InfoRow("Space left for") { Text("about ${hours(disk.freeBytes.toDouble() / rate)} of recording") }
            }
        }
        InfoRow("Upcoming") {
            val u = s.upcoming
            if (u.count == 0) {
                Text("No scheduled recordings")
            } else {
                val est = u.estimatedBytes
                val tooBig = disk != null && est != null && est > disk.freeBytes
                val estText = if (est != null) " · about ${formatBytes(est)}" + (if (tooBig) " — more than the free space" else "") else ""
                Text("${u.count} scheduled · ${formatDuration(u.minutes)}")
                if (estText.isNotEmpty()) Text(estText, color = if (tooBig) VColors.Warn else VColors.Muted)
            }
        }
        InfoRow("Playback cache") { Text(formatBytes(s.playbackCacheBytes)) }
        InfoRow("Save folder") { Text(s.saveFolder, style = VType.Small) }
    }
}

@Composable
private fun RowScope.Segment(bytes: Long, color: Color) {
    if (bytes > 0) Box(Modifier.weight(bytes.toFloat()).fillMaxHeight().background(color))
}

@Composable
private fun Legend(color: Color, text: String, outlined: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
                .then(if (outlined) Modifier.border(1.dp, VColors.Border, CircleShape) else Modifier),
        )
        Text(" $text", style = VType.Small)
    }
}

/** Label / value row, like the web dialog's <dl> grid. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InfoRow(label: String, value: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth()) {
        Muted(label, Modifier.width(124.dp))
        FlowRow(Modifier.weight(1f)) { value() }
    }
}
