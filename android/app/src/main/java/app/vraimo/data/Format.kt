package app.vraimo.data

import android.text.format.DateFormat
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

// Port of web/src/format.ts, using the device locale like Intl.DateTimeFormat(undefined, ...).

fun String.toInstant(): Instant = try {
    Instant.parse(this)
} catch (_: Exception) {
    OffsetDateTime.parse(this).toInstant()
}

private fun formatter(skeleton: String): DateTimeFormatter {
    val locale = Locale.getDefault()
    return DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale)
        .withZone(ZoneId.systemDefault())
}

private val dateTime by lazy { formatter("EEEdMMMjmm") }
private val time by lazy { formatter("jmm") }
private val dayLabel by lazy { formatter("EEEEdMMM") }
private val dateOnly by lazy { formatter("EEEdMMMyyyy") }
private val shortDay by lazy { formatter("EEEdMMM") }

fun formatDateTime(iso: String): String = dateTime.format(iso.toInstant())
fun formatTime(iso: String): String = time.format(iso.toInstant())
fun formatTime(instant: Instant): String = time.format(instant)
fun formatDay(iso: String): String = dayLabel.format(iso.toInstant()).replaceFirstChar { it.titlecase() }
fun formatDate(instant: Instant): String = dateOnly.format(instant)
/** Guide time-axis day label, e.g. "Tue 3 Dec". */
fun formatShortDay(instant: Instant): String = shortDay.format(instant)

fun formatDuration(minutes: Int): String {
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h > 0 && m > 0 -> "$h h $m min"
        h > 0 -> "$h h"
        else -> "$m min"
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "–"
    val units = listOf("B", "KB", "MB", "GB", "TB")
    val i = min(floor(ln(bytes.toDouble()) / ln(1024.0)).toInt(), units.size - 1)
    val value = bytes / 1024.0.pow(i)
    return if (i == 0) "${value.roundToInt()} ${units[i]}" else String.format(Locale.US, "%.1f %s", value, units[i])
}

fun progressFraction(p: EpgProgramme, now: Instant = Instant.now()): Float =
    progressFraction(p.startMs, p.endMs, now)

fun progressFraction(start: String, end: String, now: Instant = Instant.now()): Float =
    progressFraction(start.toInstant().toEpochMilli(), end.toInstant().toEpochMilli(), now)

private fun progressFraction(startMs: Long, endMs: Long, now: Instant): Float {
    if (endMs <= startMs) return 0f
    return ((now.toEpochMilli() - startMs).toFloat() / (endMs - startMs)).coerceIn(0f, 1f)
}

fun formatClock(seconds: Double): String {
    val s = max(0, floor(seconds).toInt())
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = (s % 60).toString().padStart(2, '0')
    return if (h > 0) "$h:${m.toString().padStart(2, '0')}:$sec" else "$m:$sec"
}

/** Duration column of the recordings list. */
fun recordingDuration(r: Recording): String {
    val ended = r.endedAt ?: return "in progress"
    val minutes = ((ended.toInstant().toEpochMilli() - r.startedAt.toInstant().toEpochMilli()) / 60_000.0).roundToInt()
    return formatDuration(max(minutes, 0))
}

/** Record defaults for an EPG programme: from now (if already started) to the programme end. */
fun programmeDefaults(p: EpgProgramme): ScheduleDefaults {
    val start = Instant.ofEpochMilli(max(System.currentTimeMillis(), p.startMs))
    val minutes = max(1, ceil((p.endMs - start.toEpochMilli()) / 60_000.0).toInt())
    return ScheduleDefaults(p.title, start, minutes)
}
