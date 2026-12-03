package app.vraimo.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vraimo.data.AudioTrack
import app.vraimo.data.EpgProgramme
import app.vraimo.data.SubtitleTrack
import app.vraimo.data.TrackChoice
import app.vraimo.data.audioTrackLabels
import app.vraimo.data.formatDay
import app.vraimo.data.formatTime
import app.vraimo.data.progressFraction
import app.vraimo.data.subtitleTrackLabels
import app.vraimo.data.userMessage
import app.vraimo.ui.theme.VColors
import app.vraimo.ui.theme.VIcons
import app.vraimo.ui.theme.VShapes
import app.vraimo.ui.theme.VType
import kotlinx.coroutines.launch

/** Record icon for icon-only buttons: a ring with a red dot (web .head-icon-btn). */
@Composable
fun RecordIcon(contentDescription: String?) {
    Box(contentAlignment = Alignment.Center) {
        Icon(VIcons.RecordRing, contentDescription, Modifier.size(22.dp))
        Box(Modifier.size(8.dp).clip(CircleShape).background(VColors.Danger))
    }
}

/** "Also watched on N other devices" (spec CHD-08). */
@Composable
fun ViewersPill(others: Int, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(VShapes.Pill)
            .background(VColors.Surface)
            .border(1.dp, VColors.Border, VShapes.Pill)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(VIcons.Viewers, null, Modifier.size(16.dp), tint = VColors.Muted)
        Text(
            "Also watched on $others other device" + if (others == 1) "" else "s",
            style = VType.Small,
            color = VColors.Muted,
        )
    }
}

enum class TrackDialogMode {
    /** Opened with the header button (spec CHD-15). */
    Settings,

    /** Opened by itself for a channel without saved preferences (spec CHD-17). */
    FirstTime,
}

/**
 * The channel's "Audio & subtitles" dialog. Offers audio only when [audio] is given and subtitles only
 * when [subtitles] is given; [onSave] throws to show an error and keep the dialog open.
 */
@Composable
fun TrackPrefsDialog(
    channelName: String,
    mode: TrackDialogMode,
    audio: Pair<List<AudioTrack>, Int>?,
    subtitles: Pair<List<SubtitleTrack>, Int?>?,
    recordingHere: Boolean,
    onSave: suspend (TrackChoice) -> Unit,
    onClose: () -> Unit,
) {
    var audioChoice by remember { mutableIntStateOf(audio?.second ?: 0) }
    var subChoice by remember { mutableStateOf(subtitles?.second) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val saveFocus = remember { FocusRequester() }
    val firstTime = mode == TrackDialogMode.FirstTime

    VDialog(onDismiss = onClose, dismissable = !saving) {
        Text("Audio & subtitles", style = VType.DialogTitle)
        Column(
            Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (firstTime) {
                val has = when {
                    audio != null && subtitles != null -> "several audio tracks and subtitles"
                    audio != null -> "several audio tracks"
                    else -> "subtitles"
                }
                Muted(
                    "$channelName has $has. Your choice is saved for this channel on all devices and can be " +
                        "changed later with the settings button.",
                    style = VType.Small,
                )
            } else {
                Muted(channelName, style = VType.Small, maxLines = 1)
            }

            audio?.let { (tracks, _) ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Audio", style = VType.Label)
                    val labels = audioTrackLabels(tracks)
                    tracks.forEachIndexed { i, t ->
                        RadioRow(labels[i], audioChoice == t.index, enabled = !saving) { audioChoice = t.index }
                    }
                    Muted(
                        "Used for everyone watching and for recordings of this channel." +
                            if (recordingHere) " Audio applies to the next recording." else "",
                        style = VType.Small,
                    )
                }
            }

            subtitles?.let { (tracks, _) ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Subtitles", style = VType.Label)
                    RadioRow("Off", subChoice == null, enabled = !saving) { subChoice = null }
                    val labels = subtitleTrackLabels(tracks)
                    tracks.forEachIndexed { i, t ->
                        RadioRow(labels[i], subChoice == t.index, enabled = !saving) { subChoice = t.index }
                    }
                    Muted("Subtitles are drawn into the picture for everyone watching this channel.", style = VType.Small)
                }
            }
        }
        error?.let { ErrorText(it) }
        DialogActions {
            VButton(if (firstTime) "Not now" else "Cancel", onClose, enabled = !saving)
            VButton(
                if (saving) "Saving…" else "Save",
                onClick = {
                    saving = true
                    error = null
                    scope.launch {
                        try {
                            onSave(
                                TrackChoice(
                                    audio = if (audio != null) audioChoice else null,
                                    subtitlesOffered = subtitles != null,
                                    subtitles = subChoice,
                                ),
                            )
                        } catch (e: Exception) {
                            error = e.userMessage()
                            saving = false
                        }
                    }
                },
                style = BtnStyle.Primary,
                enabled = !saving,
                focusRequester = saveFocus,
            )
        }
    }
    AutoFocus(saveFocus)
}

/** One choice in a single-choice list; a focusable row so it works with a TV remote. */
@Composable
private fun RadioRow(label: String, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    VButton(onClick = onSelect, modifier = Modifier.fillMaxWidth(), style = BtnStyle.Ghost, enabled = enabled) {
        Box(
            Modifier
                .size(20.dp)
                .border(2.dp, if (selected) VColors.Primary else VColors.Muted, CircleShape)
                .padding(4.dp),
        ) {
            if (selected) Box(Modifier.size(12.dp).clip(CircleShape).background(VColors.Primary))
        }
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    }
}

/**
 * Programme details and the way to record it (spec section 6).
 * @param onOpenChannel shown as "Open channel" (guide only; null on the channel page).
 * @param recordingActive a recording is running: Record is disabled for a programme on now.
 */
@Composable
fun ProgrammeDialog(
    channelName: String,
    channelLogo: String?,
    programme: EpgProgramme,
    recordingActive: Boolean,
    onRecord: () -> Unit,
    onClose: () -> Unit,
    onOpenChannel: (() -> Unit)? = null,
) {
    val now = rememberNow()
    val isNow = programme.isOn(now)
    val recordBlocked = recordingActive && isNow
    val recordFocus = remember { FocusRequester() }

    VDialog(onDismiss = onClose) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            ChannelLogo(channelLogo, size = 32.dp)
            Muted(channelName, style = VType.Small, maxLines = 1, modifier = Modifier.weight(1f))
            IconButtonV(VIcons.Close, "Close", onClose, style = BtnStyle.Ghost)
        }
        Text(programme.title, style = VType.DialogTitle)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Muted(
                "${formatDay(programme.start)} · ${formatTime(programme.start)} – ${formatTime(programme.end)}",
                style = VType.Small,
            )
            if (isNow) Pill("Now", VColors.Primary, VColors.PrimaryText)
        }
        if (isNow) ProgressBar(progressFraction(programme.start, programme.end, now))
        if (programme.description.isNotBlank()) {
            Text(
                programme.description,
                modifier = Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()),
            )
        }
        if (recordBlocked) Muted("A recording is in progress", style = VType.Small)
        DialogActions {
            onOpenChannel?.let { VButton("Open channel", it) }
            VButton(
                onClick = onRecord,
                style = BtnStyle.Primary,
                enabled = !recordBlocked,
                focusRequester = recordFocus,
            ) {
                RecDot(pulse = false)
                Text("Record")
            }
        }
    }
    // Remote users land on Record (when it can be used; otherwise the first focusable button).
    AutoFocus(recordFocus, enabled = !recordBlocked)
}
