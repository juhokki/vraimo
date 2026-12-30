package app.vraimo.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.vraimo.data.userMessage
import app.vraimo.ui.theme.LocalIsTv
import app.vraimo.ui.theme.VColors
import app.vraimo.ui.theme.VShapes
import app.vraimo.ui.theme.VType
import kotlinx.coroutines.launch

/** .dialog-backdrop + .dialog: bottom sheet on phones, centred card on TV. */
@Composable
fun VDialog(onDismiss: () -> Unit, dismissable: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    val tv = LocalIsTv.current
    Dialog(
        onDismissRequest = { if (dismissable) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .clickable(remember { MutableInteractionSource() }, null) { if (dismissable) onDismiss() }
                // TV: keep tall dialogs inside the overscan-safe area.
                .then(if (tv) Modifier.padding(vertical = 27.dp) else Modifier),
            contentAlignment = if (tv) Alignment.Center else Alignment.BottomCenter,
        ) {
            Column(
                Modifier
                    .then(if (tv) Modifier.widthIn(max = 520.dp) else Modifier.widthIn(max = 640.dp))
                    .fillMaxWidth()
                    .clip(if (tv) VShapes.Dialog else VShapes.Sheet)
                    .background(VColors.Surface)
                    .border(1.dp, VColors.Border, if (tv) VShapes.Dialog else VShapes.Sheet)
                    .clickable(remember { MutableInteractionSource() }, null) {}
                    .navigationBarsPadding()
                    .padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
        }
    }
}

@Composable
fun DialogActions(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
    ) { content() }
}

/** Port of ConfirmDialog.tsx; the caller closes it from [onConfirm] when done. */
@Composable
fun ConfirmDialog(
    title: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: suspend () -> Unit,
    /** Destructive actions (default) use the red button; others, like taking over live TV, the primary one. */
    confirmStyle: BtnStyle = BtnStyle.DangerSolid,
    body: @Composable ColumnScope.() -> Unit,
) {
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    // APP-08: on TV the confirming button has focus, so OK carries out the action; elsewhere Cancel does.
    val tv = LocalIsTv.current
    val cancelFocus = remember { FocusRequester() }
    val confirmFocus = remember { FocusRequester() }
    VDialog(onDismiss = onDismiss, dismissable = !busy) {
        Text(title, style = VType.DialogTitle)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { body() }
        error?.let { ErrorText(it) }
        DialogActions {
            VButton("Cancel", onDismiss, enabled = !busy, focusRequester = if (tv) null else cancelFocus)
            VButton(
                if (busy) "Working…" else confirmLabel,
                onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            onConfirm()
                        } catch (e: Exception) {
                            error = e.userMessage()
                            busy = false
                        }
                    }
                },
                style = confirmStyle,
                enabled = !busy,
                focusRequester = if (tv) confirmFocus else null,
            )
        }
    }
    AutoFocus(if (tv) confirmFocus else cancelFocus)
}

/** .dialog-summary */
@Composable
fun DialogSummary(title: String, vararg lines: String, small: String? = null) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(VShapes.Radius)
            .background(VColors.Surface2)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(title, style = VType.Strong, maxLines = 2, overflow = TextOverflow.Ellipsis)
        lines.forEach { Muted(it) }
        small?.let { Muted(it, style = VType.Small) }
    }
}

/** Port of ErrorDialog.tsx. */
@Composable
fun ErrorDialog(title: String, message: String, onClose: () -> Unit, onRetry: (() -> Unit)? = null) {
    val focus = remember { FocusRequester() }
    VDialog(onDismiss = onClose) {
        Text(title, style = VType.DialogTitle)
        Muted(message)
        DialogActions {
            VButton("Close", onClose, focusRequester = if (onRetry == null) focus else null)
            if (onRetry != null) {
                VButton(
                    "Try again",
                    onClick = {
                        onClose()
                        onRetry()
                    },
                    style = BtnStyle.Primary,
                    focusRequester = focus,
                )
            }
        }
    }
    AutoFocus(focus)
}

/** .sheet: full-screen form with Cancel / title / Save header (ScheduleForm). */
@Composable
fun FullScreenSheet(
    title: String,
    onCancel: () -> Unit,
    saveLabel: String,
    saveEnabled: Boolean,
    onSave: () -> Unit,
    /** Attached to the Save button, so the caller can focus it first. */
    saveFocus: FocusRequester? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tv = LocalIsTv.current
    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .background(VColors.Surface)
                .systemBarsPadding(),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    // TV: clear of the edges some TVs crop (APP-10).
                    .then(if (tv) Modifier.padding(start = 48.dp, end = 48.dp, top = 27.dp, bottom = 8.dp) else Modifier.padding(8.dp)),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                VButton("Cancel", onCancel, style = BtnStyle.Ghost)
                Text(title, style = VType.DialogTitle)
                VButton(saveLabel, onSave, style = BtnStyle.Primary, enabled = saveEnabled, focusRequester = saveFocus)
            }
            Box(Modifier.fillMaxWidth().heightIn(min = 1.dp).background(VColors.Border).padding(top = 1.dp))
            content()
        }
    }
}
