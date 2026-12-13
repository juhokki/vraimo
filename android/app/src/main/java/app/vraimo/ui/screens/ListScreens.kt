package app.vraimo.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vraimo.data.ChannelRef
import app.vraimo.data.Recording
import app.vraimo.data.Schedule
import app.vraimo.data.Status
import app.vraimo.data.formatBytes
import app.vraimo.data.formatDateTime
import app.vraimo.data.formatDuration
import app.vraimo.data.formatTime
import app.vraimo.data.recordingDuration
import app.vraimo.ui.LocalScreenPadding
import app.vraimo.ui.common.RecordingsViewModel
import app.vraimo.ui.common.ResState
import app.vraimo.ui.common.SchedulesViewModel
import app.vraimo.ui.common.rememberToast
import app.vraimo.ui.common.vraimoViewModel
import app.vraimo.ui.components.BtnStyle
import app.vraimo.ui.components.CenterMessage
import app.vraimo.ui.components.ConfirmDialog
import app.vraimo.ui.components.DialogSummary
import app.vraimo.ui.components.ErrorText
import app.vraimo.ui.components.IconButtonV
import app.vraimo.ui.components.Muted
import app.vraimo.ui.components.PageTitle
import app.vraimo.ui.components.StatusBadge
import app.vraimo.ui.components.VButton
import app.vraimo.ui.components.VCard
import app.vraimo.ui.components.WarnText
import app.vraimo.ui.theme.VColors
import app.vraimo.ui.theme.VIcons
import app.vraimo.ui.theme.VType

/** Page title + error / loading / empty states shared by the list pages. */
private fun <T> LazyListScope.listHeader(
    title: String,
    state: ResState<List<T>>,
    empty: String,
    /** Shown at the right end of the title row (e.g. the Recordings storage info button). */
    action: (@Composable () -> Unit)? = null,
) {
    item(key = "title") {
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            PageTitle(title, Modifier.weight(1f))
            action?.invoke()
        }
    }
    state.error?.let { item(key = "error") { ErrorText(it) } }
    if (state.loading && state.data == null) item(key = "loading") { CenterMessage("Loading…") }
    if (state.data?.isEmpty() == true) item(key = "empty") { CenterMessage(empty) }
}

@Composable
private fun CardHead(title: String, status: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = VType.Strong, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        StatusBadge(status)
    }
}

@Composable
private fun Actions(content: @Composable () -> Unit) {
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

/** Port of Schedules.tsx. */
@Composable
fun SchedulesScreen() {
    val vm = vraimoViewModel { _, api -> SchedulesViewModel(api) }
    val loaded by vm.schedules.state.collectAsStateWithLifecycle()
    // Without the ones just removed (SCH-04), so the empty message shows at once too.
    val state = loaded.copy(data = loaded.data?.filter { it.id !in vm.gone })
    var editing by remember { mutableStateOf<Schedule?>(null) }
    var removing by remember { mutableStateOf<Schedule?>(null) }
    val toast = rememberToast()

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = LocalScreenPadding.current,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        listHeader("Schedules", state, "No upcoming schedules. Pick a channel to record.")
        items(state.data.orEmpty(), key = { it.id }) { s ->
            VCard(Modifier.fillMaxWidth()) {
                CardHead(s.title, s.status)
                Muted(s.channelName, maxLines = 1)
                Row {
                    Text("${formatDateTime(s.startTime)} – ${formatTime(s.endTime)} ")
                    Muted("(${formatDuration(s.durationMinutes)})")
                }
                s.error?.let { ErrorText(it, small = true) }
                Actions {
                    if (s.status == Status.SCHEDULED) VButton("Edit", { editing = s })
                    VButton(if (s.status == Status.RECORDING) "Stop" else "Delete", { removing = s }, style = BtnStyle.Danger)
                }
            }
        }
    }

    editing?.let { s ->
        ScheduleFormSheet(
            channel = ChannelRef(s.channelId, s.channelName),
            schedule = s,
            onClose = { editing = null },
            onSaved = {
                editing = null
                vm.schedules.refresh()
            },
        )
    }

    removing?.let { s ->
        val stopping = s.status == Status.RECORDING
        ConfirmDialog(
            title = if (stopping) "Stop recording?" else "Delete schedule?",
            confirmLabel = if (stopping) "Stop recording" else "Delete",
            onDismiss = { removing = null },
            onConfirm = {
                vm.api.deleteSchedule(s.id)
                vm.gone += s.id
                toast(if (stopping) "Recording stopped" else "Schedule deleted")
                removing = null
                vm.schedules.refresh()
            },
        ) {
            DialogSummary(s.title, s.channelName, small = "${formatDateTime(s.startTime)} – ${formatTime(s.endTime)}")
            Muted(
                if (stopping) {
                    "The recording stops now. The part recorded so far is kept in Recordings."
                } else {
                    "The schedule is removed. Any existing recordings are kept."
                },
            )
        }
    }
}

/** Port of Recordings.tsx. */
@Composable
fun RecordingsScreen(onPlay: (Int) -> Unit) {
    val vm = vraimoViewModel { _, api -> RecordingsViewModel(api) }
    val loaded by vm.recordings.state.collectAsStateWithLifecycle()
    // Without the ones just removed (SCH-04), so the empty message shows at once too.
    val state = loaded.copy(data = loaded.data?.filter { it.id !in vm.gone })
    var deleting by remember { mutableStateOf<Recording?>(null) }
    var showStorage by remember { mutableStateOf(false) }
    val toast = rememberToast()

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = LocalScreenPadding.current,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        listHeader("Recordings", state, "No recordings yet.") {
            IconButtonV(
                VIcons.Info,
                "Storage info",
                { showStorage = true },
                style = BtnStyle.Ghost,
                tint = VColors.Primary,
            )
        }
        items(state.data.orEmpty(), key = { it.id }) { r ->
            VCard(Modifier.fillMaxWidth()) {
                CardHead(r.title, r.status)
                Muted(r.channelName, maxLines = 1)
                Text("${formatDateTime(r.startedAt)} · ${recordingDuration(r)} · ${formatBytes(r.sizeBytes)}")
                if (r.retryCount > 0) WarnText("Stream reconnected ${r.retryCount}×")
                r.error?.let { ErrorText(it, small = true) }
                Muted(r.fileName, style = VType.Small, maxLines = 1)
                if (r.playable || r.status != Status.RECORDING) {
                    Actions {
                        if (r.playable) VButton("Play", { onPlay(r.id) }, style = BtnStyle.Primary)
                        if (r.status != Status.RECORDING) VButton("Delete", { deleting = r }, style = BtnStyle.Danger)
                    }
                }
            }
        }
    }

    if (showStorage) RecordingStorageDialog(vm.storage) { showStorage = false }

    deleting?.let { r ->
        ConfirmDialog(
            title = "Delete recording?",
            confirmLabel = "Delete",
            onDismiss = { deleting = null },
            onConfirm = {
                vm.api.deleteRecording(r.id)
                vm.gone += r.id
                toast("Recording deleted")
                deleting = null
                vm.recordings.refresh()
            },
        ) {
            DialogSummary(r.title, r.channelName, small = "${formatDateTime(r.startedAt)} · ${formatBytes(r.sizeBytes)}")
            Muted("The video file is permanently deleted from disk. This cannot be undone.")
        }
    }
}
