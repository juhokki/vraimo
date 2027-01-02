package app.vraimo.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.vraimo.data.ChannelRef
import app.vraimo.data.LiveInfo
import app.vraimo.data.Schedule
import app.vraimo.data.ScheduleDefaults
import app.vraimo.data.ScheduleInput
import app.vraimo.data.VraimoApi
import app.vraimo.data.formatDate
import app.vraimo.data.formatTime
import app.vraimo.data.toInstant
import app.vraimo.data.userMessage
import app.vraimo.ui.common.LocalApi
import app.vraimo.ui.common.liveStatusStore
import app.vraimo.ui.common.rememberToast
import app.vraimo.ui.components.BtnStyle
import app.vraimo.ui.components.ConfirmDialog
import app.vraimo.ui.components.DialogSummary
import app.vraimo.ui.components.AutoFocus
import app.vraimo.ui.components.ErrorText
import app.vraimo.ui.components.FullScreenSheet
import app.vraimo.ui.components.Muted
import app.vraimo.ui.components.VButton
import app.vraimo.ui.theme.LocalIsTv
import app.vraimo.ui.theme.VColors
import app.vraimo.ui.theme.VIcons
import app.vraimo.ui.theme.VType
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

private const val MAX_MINUTES = 1440L
// A schedule starting within this window starts right away and takes the stream from live viewers.
private const val STARTS_NOW_SECONDS = 60L

private fun Instant.toLocalMinute(): LocalDateTime =
    LocalDateTime.ofInstant(this, ZoneId.systemDefault()).truncatedTo(ChronoUnit.MINUTES)

private fun LocalDateTime.toInstant(): Instant = atZone(ZoneId.systemDefault()).toInstant()

/** Form state + submit logic of ScheduleForm.tsx. */
class ScheduleFormState(private val channel: ChannelRef, private val schedule: Schedule?, defaults: ScheduleDefaults?) {
    /** Read-only: the programme title, the schedule's title, or the channel name for a manual recording. */
    val title: String = schedule?.title ?: defaults?.title ?: channel.name
    private val initialStart = schedule?.startTime?.toInstant() ?: defaults?.start ?: Instant.now()
    // Start and end are set independently.
    var start by mutableStateOf(initialStart.toLocalMinute())
    var end by mutableStateOf(
        initialStart.plusSeconds(60L * (schedule?.durationMinutes ?: defaults?.durationMinutes ?: 60)).toLocalMinute(),
    )
    var error by mutableStateOf<String?>(null)
    var saving by mutableStateOf(false)
        private set

    /** The input to save, or null (with [error] set) when a field is invalid (spec SF-04). */
    fun validInput(): ScheduleInput? {
        // A start in the past means "now" (e.g. a programme that has already begun, or a dialog left open).
        val startAt = maxOf(start.toInstant(), Instant.now())
        val minutes = (Duration.between(startAt, end.toInstant()).seconds + 30) / 60
        error = when {
            minutes < 1 -> "End must be after start"
            minutes > MAX_MINUTES -> "Recording can be at most 24 hours"
            else -> null
        }
        if (error != null) return null
        return ScheduleInput(channel.id, title.trim(), startAt.toString(), minutes.toInt())
    }

    /** Starts within a minute: needs the single provider connection right away. */
    fun startsNow(): Boolean = start.toInstant() <= Instant.now().plusSeconds(STARTS_NOW_SECONDS)

    suspend fun save(api: VraimoApi, input: ScheduleInput): Schedule? {
        saving = true
        error = null
        return try {
            if (schedule != null) api.updateSchedule(schedule.id, input) else api.createSchedule(input)
        } catch (e: Exception) {
            error = e.userMessage()
            null
        } finally {
            saving = false
        }
    }
}

/** Port of ScheduleForm.tsx: create (from defaults) or edit (schedule) a recording. */
@Composable
fun ScheduleFormSheet(
    channel: ChannelRef,
    schedule: Schedule? = null,
    defaults: ScheduleDefaults? = null,
    onClose: () -> Unit,
    onSaved: (Schedule) -> Unit,
) {
    val api = LocalApi.current
    val form = remember { ScheduleFormState(channel, schedule, defaults) }
    val toast = rememberToast()
    val store = liveStatusStore()
    val scope = rememberCoroutineScope()
    // Recording now would stop live TV for these viewers: ask first (spec SF-06).
    var pending by remember { mutableStateOf<Pair<ScheduleInput, LiveInfo>?>(null) }

    suspend fun save(input: ScheduleInput) {
        form.save(api, input)?.let { saved ->
            toast(if (schedule != null) "Schedule saved" else "Scheduled \"${saved.title}\"")
            store.refresh() // The badge in the navigation (APP-11)
            onSaved(saved)
        }
    }
    // Save is focused first, so OK saves the suggested times at once.
    val saveFocus = remember { FocusRequester() }
    val tv = LocalIsTv.current

    FullScreenSheet(
        title = if (schedule != null) "Edit schedule" else "Record",
        onCancel = onClose,
        saveLabel = if (form.saving) "Saving…" else "Save",
        saveEnabled = !form.saving,
        saveFocus = saveFocus,
        onSave = {
            scope.launch {
                val input = form.validInput() ?: return@launch
                if (form.startsNow()) {
                    val live = store.reload()?.live
                    if (live != null && live.viewers > 0) {
                        pending = input to live
                        return@launch
                    }
                }
                save(input)
            }
        },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                // TV: clear of the edges some TVs crop (APP-10).
                .then(if (tv) Modifier.padding(start = 48.dp, end = 48.dp, top = 16.dp, bottom = 27.dp) else Modifier.padding(16.dp))
                .widthIn(max = 640.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Title and channel are shown, not edited.
            if (form.title == channel.name) DialogSummary(channel.name) else DialogSummary(form.title, channel.name)

            Field("Start") {
                DateTimePicker(value = form.start, onChange = { form.start = it })
            }

            Field("End") {
                DateTimePicker(value = form.end, onChange = { form.end = it })
            }

            form.error?.let { ErrorText(it) }
        }
    }
    AutoFocus(saveFocus)

    pending?.let { (input, live) ->
        ConfirmDialog(
            title = "Start recording?",
            confirmLabel = "Record",
            confirmStyle = BtnStyle.Primary,
            onDismiss = { pending = null },
            onConfirm = {
                pending = null
                save(input)
            },
        ) {
            DialogSummary(live.channelName, small = "Being watched on ${plural(live.viewers, "device")}")
            Muted(
                "Only one channel can be streamed at a time. Recording ${channel.name} now stops live TV for " +
                    if (live.viewers == 1) "that viewer." else "those viewers.",
            )
        }
    }
}

@Composable
private fun Field(label: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // TV: centred above the steppers, which are centred too (SF-01).
        if (LocalIsTv.current) {
            Text(label, Modifier.fillMaxWidth(), style = VType.Label, textAlign = TextAlign.Center)
        } else {
            Text(label, style = VType.Label)
        }
        content()
    }
}

/** A local date and time, to the minute: pickers on phones, steppers on TV. */
@Composable
private fun DateTimePicker(value: LocalDateTime, onChange: (LocalDateTime) -> Unit) {
    if (LocalIsTv.current) TvDateTimePicker(value, onChange) else PhoneDateTimePicker(value, onChange)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PhoneDateTimePicker(value: LocalDateTime, onChange: (LocalDateTime) -> Unit) {
    var pickDate by remember { mutableStateOf(false) }
    var pickTime by remember { mutableStateOf(false) }
    val is24h = android.text.format.DateFormat.is24HourFormat(LocalContext.current)
    val instant = value.toInstant()

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        VButton(formatDate(instant), { pickDate = true }, Modifier.weight(1f))
        VButton(formatTime(instant), { pickTime = true }, Modifier.weight(0.6f))
    }

    if (pickDate) {
        // DatePicker works in UTC midnights.
        val state = rememberDatePickerState(
            initialSelectedDateMillis = value.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { pickDate = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let {
                        val date = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()
                        onChange(LocalDateTime.of(date, value.toLocalTime()))
                    }
                    pickDate = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickDate = false }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }

    if (pickTime) {
        val state = rememberTimePickerState(value.hour, value.minute, is24h)
        AlertDialog(
            onDismissRequest = { pickTime = false },
            confirmButton = {
                TextButton(onClick = {
                    onChange(LocalDateTime.of(value.toLocalDate(), LocalTime.of(state.hour, state.minute)))
                    pickTime = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickTime = false }) { Text("Cancel") } },
            text = { TimePicker(state) },
            containerColor = VColors.Surface,
        )
    }
}

/**
 * Remote-friendly date and time: the day stepper on one row, the hour and minute steppers on the next. The
 * labels have fixed widths, so the Start and End pickers line up.
 */
@Composable
private fun TvDateTimePicker(value: LocalDateTime, onChange: (LocalDateTime) -> Unit) {
    // SF-01: both rows as wide as the wider one (the first − and last + line up), centred in the dialog.
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
    Column(Modifier.width(IntrinsicSize.Max), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Stepper(
            label = formatDate(value.toInstant()),
            onMinus = { onChange(value.minusDays(1)) },
            onPlus = { onChange(value.plusDays(1)) },
            width = 150.dp,
            what = "day",
            stretch = true,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Stepper(
                label = value.hour.toString().padStart(2, '0'),
                onMinus = { onChange(value.minusHours(1)) },
                onPlus = { onChange(value.plusHours(1)) },
                width = 32.dp,
                what = "hour",
            )
            // The padding keeps the hour's + and the minute's − clearly apart.
            Text(":", Modifier.padding(horizontal = 20.dp), style = VType.SectionTitle)
            Stepper(
                label = value.minute.toString().padStart(2, '0'),
                onMinus = { onChange(value.minusMinutes(1)) },
                onPlus = { onChange(value.plusMinutes(1)) },
                width = 32.dp,
                what = "minute",
            )
        }
    }
    }
}

@Composable
private fun Stepper(label: String, onMinus: () -> Unit, onPlus: () -> Unit, width: Dp, what: String, stretch: Boolean = false) {
    Row(if (stretch) Modifier.fillMaxWidth() else Modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        VButton(onClick = onMinus) {
            androidx.compose.material3.Icon(VIcons.Minus, "Previous $what")
        }
        // A stepper stretched to its row's width gives the label the extra room.
        Text(label, textAlign = TextAlign.Center, maxLines = 1, modifier = if (stretch) Modifier.weight(1f).widthIn(min = width) else Modifier.width(width))
        VButton(onClick = onPlus) {
            androidx.compose.material3.Icon(VIcons.Plus, "Next $what")
        }
    }
}
