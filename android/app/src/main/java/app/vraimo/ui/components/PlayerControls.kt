package app.vraimo.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vraimo.data.formatClock
import app.vraimo.player.PlaybackController
import app.vraimo.ui.theme.LocalIsTv
import app.vraimo.ui.theme.VColors
import app.vraimo.ui.theme.VIcons
import app.vraimo.ui.theme.VType
import kotlinx.coroutines.delay

private const val HIDE_MS = 3_000L
private const val SKIP_MS = 10_000L
/** A remote's seek reaches the player this long after the last press (spec PC-06). */
private const val SEEK_SETTLE_MS = 400L
/** TV: Left/Right on the seek bar, or while the controls are hidden (spec PC-06). */
private const val REMOTE_SKIP_MS = 30_000L

/**
 * Full-screen player with custom controls (spec PC-01…): a top bar (back, title, subtitle), and a bottom
 * bar with play/pause, mute, a seek bar and ±10 s for recordings, and the page's [actions]. While playing,
 * the controls hide after a few seconds; a tap (phones) or any key (TV) brings them back. With no
 * [controller] (nothing playing), only the bars with back and the actions show, over the [stage].
 */
@Composable
fun PlayerScaffold(
    title: String,
    subtitle: String?,
    onBack: () -> Unit,
    controller: PlaybackController?,
    modifier: Modifier = Modifier,
    live: Boolean = false,
    seekable: Boolean = false,
    /** Replaces plain play/pause, e.g. live TV releases the stream on pause (spec CHD-19). */
    onTogglePlay: (() -> Unit)? = null,
    topExtra: @Composable RowScope.() -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    stage: @Composable BoxScope.() -> Unit,
) {
    val tv = LocalIsTv.current
    val ui = controller?.ui?.collectAsStateWithLifecycle()?.value
    val canHide = ui != null && !ui.paused
    var visible by remember { mutableStateOf(true) }
    // Bumped on every interaction, restarting the hide countdown.
    var poke by remember { mutableIntStateOf(0) }
    // TV: the bars' buttons stay clear of the edges some TVs crop (spec APP-10); their gradients don't.
    val edge = if (tv) 48.dp else 8.dp
    val rootFocus = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }
    val seekFocus = remember { FocusRequester() }
    // The player itself (not one of its buttons) holds the focus, e.g. while the controls are hidden.
    var rootFocused by remember { mutableStateOf(false) }
    // Move focus to play/pause or the seek bar once it is on screen: they only exist after the controls
    // have appeared.
    var focusTarget by remember { mutableStateOf<FocusRequester?>(null) }
    LaunchedEffect(focusTarget, visible) {
        val target = focusTarget
        if (target != null && visible) {
            target.requestFocusWhenReady()
            focusTarget = null
        }
    }

    // TV: where Left/Right presses have moved to; the player seeks there once they stop (spec PC-06).
    var seekTarget by remember(controller) { mutableStateOf<Long?>(null) }
    val seekBy = { deltaMs: Long ->
        if (controller != null && ui != null) {
            val end = if (ui.durationMs > 0) ui.durationMs else Long.MAX_VALUE
            seekTarget = ((seekTarget ?: controller.player.currentPosition) + deltaMs).coerceIn(0, end)
        }
    }
    LaunchedEffect(seekTarget) {
        val target = seekTarget ?: return@LaunchedEffect
        delay(SEEK_SETTLE_MS)
        controller?.seekTo(target)
        seekTarget = null
    }
    // The ±10 s buttons seek at once, from where a remote's seek under way has got to.
    val skip = { deltaMs: Long ->
        controller?.let { it.seekTo((seekTarget ?: it.player.currentPosition) + deltaMs) }
        seekTarget = null
    }
    val positionMs = seekTarget ?: ui?.positionMs ?: 0
    // The OK press that was used here, until it is let go: focus moves to a button meanwhile, which would
    // otherwise be pressed by the rest of it (spec PC-06).
    var usedOk by remember { mutableStateOf<Key?>(null) }

    val show = {
        visible = true
        poke++
    }
    LaunchedEffect(canHide, visible, poke) {
        if (!canHide) {
            visible = true
            return@LaunchedEffect
        }
        if (visible) {
            delay(HIDE_MS)
            visible = false
            // Keep the focus inside the player, so the next key press still arrives.
            if (tv) runCatching { rootFocus.requestFocus() }
        }
    }
    // TV: Back first hides the controls, then leaves (the screen's own Back handling).
    BackHandler(enabled = tv && visible && canHide) {
        visible = false
        runCatching { rootFocus.requestFocus() }
    }

    Box(
        modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(rootFocus)
            .onFocusChanged { rootFocused = it.isFocused }
            .focusable()
            .onPreviewKeyEvent { e ->
                if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) usedOk = null
                if (usedOk != null && e.key == usedOk) {
                    if (e.type == KeyEventType.KeyUp) usedOk = null
                    return@onPreviewKeyEvent true
                }
                if (e.type != KeyEventType.KeyDown || e.key == Key.Back) return@onPreviewKeyEvent false
                // Left/Right with a seek bar skip 30 s and focus the seek bar, so more presses keep seeking
                // (spec PC-06). This also covers a press that comes before the focus has reached the seek bar.
                val step = when (e.key) {
                    Key.DirectionLeft -> -REMOTE_SKIP_MS
                    Key.DirectionRight -> REMOTE_SKIP_MS
                    else -> 0L
                }
                val seek = step != 0L && seekable && controller != null && ui != null
                if (!visible || (rootFocused && controller != null)) {
                    // OK while the controls are hidden pauses a recording at once; the controls come back with it.
                    // Live TV would lose its stream, so there it only shows them, ready for a second OK.
                    val ok = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
                    if (!visible && ok && !live && controller != null) (onTogglePlay ?: controller::togglePlay)()
                    if (ok) usedOk = e.key
                    if (seek) seekBy(step)
                    // Other keys only bring the controls back, with focus on play/pause (a press while they show
                    // but no button has focus goes to play/pause first).
                    show()
                    if (controller != null) focusTarget = if (seek) seekFocus else playFocus
                    true
                } else {
                    poke++
                    false
                }
            }
            .pointerInput(canHide) {
                detectTapGestures {
                    if (visible && canHide) visible = false else show()
                }
            },
    ) {
        stage()

        AnimatedVisibility(visible, Modifier.align(Alignment.TopCenter), enter = fadeIn(), exit = fadeOut()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.7f), Color.Transparent)))
                    .padding(start = edge, end = if (tv) edge else 16.dp, top = if (tv) 27.dp else 12.dp, bottom = 28.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ControlButton(VIcons.Back, "Back", onBack)
                Column(Modifier.weight(1f)) {
                    Text(title, color = Color.White, style = VType.SectionTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    // Live stream playing: a "Live" badge leads the line, before the programme on now (spec CHD-01).
                    val liveBadge = live && controller != null && ui?.paused == false
                    if (liveBadge || subtitle != null) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (liveBadge) LiveBadge()
                            subtitle?.let {
                                Text(it, color = Color.White.copy(alpha = 0.8f), style = VType.Small, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                topExtra()
            }
        }

        AnimatedVisibility(visible, Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.75f))))
                    .padding(start = edge, end = edge, top = 28.dp, bottom = if (tv) 27.dp else 8.dp),
            ) {
                if (controller != null && ui != null && seekable) SeekBar(controller, positionMs, ui.durationMs, seekFocus, seekBy) { poke++ }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (controller != null && ui != null) {
                        ControlButton(
                            if (ui.paused) VIcons.Play else VIcons.Pause,
                            if (ui.paused) "Play" else "Pause",
                            onTogglePlay ?: controller::togglePlay,
                            focusRequester = playFocus,
                        )
                        if (seekable) {
                            ControlButton(VIcons.Rewind, "Back 10 seconds", { skip(-SKIP_MS) })
                            ControlButton(VIcons.FastForward, "Forward 10 seconds", { skip(SKIP_MS) })
                        }
                        ControlButton(
                            if (ui.muted) VIcons.Muted else VIcons.Volume,
                            if (ui.muted) "Unmute" else "Mute",
                            controller::toggleMute,
                        )
                        if (seekable) {
                            val time = formatClock(positionMs / 1000.0) +
                                if (ui.durationMs > 0) " / " + formatClock(ui.durationMs / 1000.0) else ""
                            Text(time, color = Color.White, style = VType.Small, modifier = Modifier.padding(start = 6.dp))
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    actions()
                }
            }
        }
    }

    // TV: start with focus on play/pause, or inside the player so keys arrive.
    LaunchedEffect(tv, controller != null) {
        if (!tv) return@LaunchedEffect
        // Without a video the page focuses its own content (e.g. the play button).
        if (controller != null) playFocus.requestFocusWhenReady()
    }
}

/** A round icon button for the player's bars; also used for the page's actions. */
@Composable
fun ControlButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    focusRequester: FocusRequester? = null,
    tint: Color = Color.White,
) {
    VButton(onClick, style = BtnStyle.Ghost, enabled = enabled, focusRequester = focusRequester) {
        Icon(icon, label, Modifier.size(24.dp), tint = if (enabled) tint else tint.copy(alpha = 0.4f))
    }
}

/** Position slider; on TV, Left/Right on it skips 30 s. */
@Composable
private fun SeekBar(
    controller: PlaybackController,
    positionMs: Long,
    durationMs: Long,
    focusRequester: FocusRequester,
    /** Left/Right on a remote: moves the position by this many ms. */
    onSeekBy: (Long) -> Unit,
    onInteract: () -> Unit,
) {
    // A fraction of the duration: SliderState's range is fixed, but a recording in progress keeps growing.
    val state = remember { SliderState(0f, 0, 0f..1f) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(positionMs, durationMs, dragging) {
        if (!dragging) state.value = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    }
    Slider(
        state = state,
        onValueChange = {
            dragging = true
            state.value = it
            onInteract()
        },
        onValueChangeFinished = {
            controller.seekTo((state.value * durationMs).toLong())
            dragging = false
        },
        colors = SliderDefaults.colors(
            thumbColor = Color.White,
            activeTrackColor = VColors.Primary,
            inactiveTrackColor = Color.White.copy(alpha = 0.3f),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .focusRequester(focusRequester)
            .onPreviewKeyEvent { e ->
                val step = when (e.key) {
                    Key.DirectionLeft -> -REMOTE_SKIP_MS
                    Key.DirectionRight -> REMOTE_SKIP_MS
                    else -> return@onPreviewKeyEvent false
                }
                // The slider must not see the key's release either: it would seek back to where the bar was.
                if (e.type == KeyEventType.KeyDown) {
                    onSeekBy(step)
                    onInteract()
                }
                true
            },
    )
}
