package app.vraimo.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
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
import app.vraimo.ui.components.IconButtonV
import app.vraimo.ui.components.Muted
import app.vraimo.ui.components.VButton
import app.vraimo.ui.components.VChip
import app.vraimo.ui.components.VTextField
import app.vraimo.ui.theme.LocalIsTv
import app.vraimo.ui.theme.VColors
import app.vraimo.ui.theme.VIcons
import app.vraimo.ui.theme.VType
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

private val DURATION_PRESETS = listOf(30, 60, 90, 120)
// A schedule starting within this window starts right away and takes the stream from live viewers.
private const val STARTS_NOW_SECONDS = 60L

private fun Instant.toLocalMinute(): LocalDateTime =
    LocalDateTime.ofInstant(this, ZoneId.systemDefault()).truncatedTo(ChronoUnit.MINUTES)

private fun LocalDateTime.toInstant(): Instant = atZone(ZoneId.systemDefault()).toInstant()

/** Form state + submit logic of ScheduleForm.tsx. */
class ScheduleFormState(private val channel: ChannelRef, private val schedule: Schedule?, defaults: ScheduleDefaults?) {
    var title by mutableStateOf(schedule?.title ?: defaults?.title ?: channel.name)
    var start by mutableStateOf((schedule?.startTime?.toInstant() ?: defaults?.start ?: Instant.now()).toLocalMinute())
    var duration by mutableStateOf((schedule?.durationMinutes ?: defaults?.durationMinutes ?: 60).toString())
    var error by mutableStateOf<String?>(null)
    var saving by mutableStateOf(false)
        private set

    /** The input to save, or null (with [error] set) when a field is invalid (spec SF-04). */
    fun validInput(): ScheduleInput? {
        val minutes = duration.trim().toIntOrNull()
        if (minutes == null || minutes < 1 || minutes > 1440) {
            error = "Duration must be 1–1440 minutes"
            return null
        }
        error = null
        return ScheduleInput(channel.id, title.trim(), start.toInstant().toString(), minutes)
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
    val tv = LocalIsTv.current
    val form = remember { ScheduleFormState(channel, schedule, defaults) }
    val toast = rememberToast()
    val store = liveStatusStore()
    val scope = rememberCoroutineScope()
    // Recording now would stop live TV for these viewers: ask first (spec SF-06).
    var pending by remember { mutableStateOf<Pair<ScheduleInput, LiveInfo>?>(null) }

    suspend fun save(input: ScheduleInput) {
        form.save(api, input)?.let { saved ->
            toast(if (schedule != null) "Schedule saved" else "Scheduled \"${saved.title}\"")
            onSaved(saved)
        }
    }
    val firstFocus = remember { FocusRequester() }

    FullScreenSheet(
        title = if (schedule != null) "Edit schedule" else "Record",
        onCancel = onClose,
        saveLabel = if (form.saving) "Saving…" else "Save",
        saveEnabled = !form.saving,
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
                .padding(16.dp)
                .widthIn(max = 640.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Muted(channel.name, maxLines = 1)

            Field("Title") {
                VTextField(
                    form.title,
                    { form.title = it },
                    Modifier.fillMaxWidth(),
                    placeholder = channel.name,
                    accept = { it.length <= 200 },
                )
            }

            Field("Start") {
                if (tv) {
                    TvStartPicker(form, firstFocus)
                } else {
                    PhoneStartPicker(form)
                }
            }

            Field("Duration (minutes)") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (tv) {
                        IconButtonV(VIcons.Minus, "5 minutes less", {
                            form.duration = ((form.duration.toIntOrNull() ?: 60) - 5).coerceIn(1, 1440).toString()
                        })
                    }
                    VTextField(
                        form.duration,
                        { form.duration = it },
                        Modifier.weight(1f),
                        accept = { v -> v.all { it.isDigit() } && v.length <= 4 },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    if (tv) {
                        IconButtonV(VIcons.Plus, "5 minutes more", {
                            form.duration = ((form.duration.toIntOrNull() ?: 60) + 5).coerceIn(1, 1440).toString()
                        })
                    }
                }
            }
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DURATION_PRESETS.forEach { m ->
                    VChip("$m min", selected = form.duration.toIntOrNull() == m) { form.duration = m.toString() }
                }
            }

            form.error?.let { ErrorText(it) }
        }
    }
    // On phones nothing is focused, so the keyboard stays hidden until the user taps a field.
    if (tv) AutoFocus(firstFocus)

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
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = VType.Label)
        content()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PhoneStartPicker(form: ScheduleFormState) {
    var pickDate by remember { mutableStateOf(false) }
    var pickTime by remember { mutableStateOf(false) }
    val is24h = android.text.format.DateFormat.is24HourFormat(LocalContext.current)
    val start = form.start.toInstant()

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        VButton(formatDate(start), { pickDate = true }, Modifier.weight(1f))
        VButton(formatTime(start), { pickTime = true }, Modifier.weight(0.6f))
        VButton("Now", { form.start = Instant.now().toLocalMinute() })
    }

    if (pickDate) {
        // DatePicker works in UTC midnights.
        val state = rememberDatePickerState(
            initialSelectedDateMillis = form.start.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { pickDate = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let {
                        val date = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()
                        form.start = LocalDateTime.of(date, form.start.toLocalTime())
                    }
                    pickDate = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickDate = false }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }

    if (pickTime) {
        val state = rememberTimePickerState(form.start.hour, form.start.minute, is24h)
        AlertDialog(
            onDismissRequest = { pickTime = false },
            confirmButton = {
                TextButton(onClick = {
                    form.start = LocalDateTime.of(form.start.toLocalDate(), LocalTime.of(state.hour, state.minute))
                    pickTime = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickTime = false }) { Text("Cancel") } },
            text = { TimePicker(state) },
            containerColor = VColors.Surface,
        )
    }
}

/** Remote-friendly start time: day / hour / minute steppers. */
@Composable
private fun TvStartPicker(form: ScheduleFormState, firstFocus: FocusRequester) {
    val start = form.start.toInstant()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Stepper(
            label = formatDate(start),
            onMinus = { form.start = form.start.minusDays(1) },
            onPlus = { form.start = form.start.plusDays(1) },
            minusFocus = firstFocus,
            width = 280,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Stepper(
                label = form.start.hour.toString().padStart(2, '0'),
                onMinus = { form.start = form.start.minusHours(1) },
                onPlus = { form.start = form.start.plusHours(1) },
            )
            Text(":", style = VType.SectionTitle)
            Stepper(
                label = form.start.minute.toString().padStart(2, '0'),
                onMinus = { form.start = form.start.minusMinutes(1) },
                onPlus = { form.start = form.start.plusMinutes(1) },
            )
            Muted(formatTime(start))
            VButton("Now", { form.start = Instant.now().toLocalMinute() })
        }
    }
}

@Composable
private fun Stepper(
    label: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    minusFocus: FocusRequester? = null,
    width: Int = 56,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        VButton(onClick = onMinus, focusRequester = minusFocus) {
            androidx.compose.material3.Icon(VIcons.Minus, "Decrease")
        }
        Text(label, textAlign = TextAlign.Center, modifier = Modifier.widthIn(min = width.dp))
        VButton(onClick = onPlus) {
            androidx.compose.material3.Icon(VIcons.Plus, "Increase")
        }
    }
}
