package app.vraimo.ui.components

import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.vraimo.data.Status
import app.vraimo.ui.theme.LocalIsTv
import app.vraimo.ui.theme.VColors
import app.vraimo.ui.theme.VIcons
import app.vraimo.ui.theme.VShapes
import app.vraimo.ui.theme.VType
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import java.time.Instant

val TapSize = 44.dp

/** Focus ring + slight zoom on TV, like the web :focus-visible outline. */
@Composable
/**
 * Focus indication: a border, and on TV a slight zoom. Pass [grow] = false where the element sits
 * edge to edge with its neighbours (e.g. EPG cells): a wide element would grow under them.
 */
fun Modifier.focusRing(focused: Boolean, shape: Shape, color: Color = VColors.Primary, grow: Boolean = true): Modifier {
    val tv = LocalIsTv.current
    return this
        .then(if (focused && tv && grow) Modifier.scale(1.04f) else Modifier)
        .then(if (focused) Modifier.border(if (tv) 3.dp else 2.dp, color, shape) else Modifier)
}

enum class BtnStyle { Default, Primary, Danger, DangerSolid, Ghost }

/** .btn / .btn-primary / .btn-danger / .btn-danger-solid / .btn-ghost */
@Composable
fun VButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: BtnStyle = BtnStyle.Default,
    enabled: Boolean = true,
    focusRequester: FocusRequester? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val pressed by interaction.collectIsPressedAsState()
    val (bg, border, fg) = when (style) {
        BtnStyle.Default -> Triple(VColors.Surface2, VColors.Border, VColors.Text)
        BtnStyle.Primary -> {
            val c = if (pressed) VColors.PrimaryHover else VColors.Primary
            Triple(c, c, VColors.PrimaryText)
        }
        BtnStyle.Danger -> Triple(VColors.Surface2, VColors.Border, VColors.Danger)
        BtnStyle.DangerSolid -> Triple(VColors.Danger, VColors.Danger, Color.White)
        BtnStyle.Ghost -> Triple(Color.Transparent, Color.Transparent, VColors.Text)
    }
    val ringColor = if (style == BtnStyle.Primary || style == BtnStyle.DangerSolid) VColors.Text else VColors.Primary
    Row(
        modifier = modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .focusRing(focused, VShapes.Radius, ringColor)
            .heightIn(min = TapSize)
            .clip(VShapes.Radius)
            .background(bg)
            .border(1.dp, border, VShapes.Radius)
            .alpha(if (enabled) 1f else 0.5f)
            .clickable(
                interactionSource = interaction,
                indication = ripple(),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(LocalContentColor provides fg, LocalTextStyle provides VType.Body.copy(color = fg)) {
            content()
        }
    }
}

@Composable
fun VButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: BtnStyle = BtnStyle.Default,
    enabled: Boolean = true,
    focusRequester: FocusRequester? = null,
) = VButton(onClick, modifier, style, enabled, focusRequester) { Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis) }

@Composable
fun IconButtonV(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    style: BtnStyle = BtnStyle.Default,
    /** Overrides the style's content color (e.g. VColors.Primary like the web's .back-link / .refresh-btn). */
    tint: Color? = null,
) = VButton(onClick, modifier, style, enabled) {
    Icon(icon, contentDescription, Modifier.size(20.dp), tint = tint ?: LocalContentColor.current)
}

/** .card — optionally clickable/focusable (TV lists). */
@Composable
fun VCard(
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    onClick: (() -> Unit)? = null,
    contentPadding: Dp = 12.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Column(
        modifier = modifier
            .then(if (focused) Modifier.focusRing(true, VShapes.Radius) else Modifier)
            .clip(VShapes.Radius)
            .background(VColors.Surface)
            .border(1.dp, if (highlighted) VColors.Primary else VColors.Border, VShapes.Radius)
            .then(
                if (onClick != null) {
                    Modifier.clickable(interaction, ripple(), onClick = onClick)
                } else {
                    Modifier
                },
            )
            .padding(contentPadding),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) { content() }
}

@Composable
fun StatusBadge(status: String) {
    val (bg, fg) = when (status) {
        Status.SCHEDULED -> VColors.Surface2 to VColors.Primary
        Status.RECORDING -> VColors.Danger to Color.White
        Status.COMPLETED -> VColors.Surface2 to VColors.Ok
        Status.FAILED -> VColors.Surface2 to VColors.Danger
        else -> VColors.Surface2 to VColors.Muted
    }
    Pill(status, bg, fg)
}

@Composable
fun Pill(text: String, bg: Color, fg: Color, shape: Shape = VShapes.Pill) {
    Text(
        text,
        style = VType.Badge,
        color = fg,
        maxLines = 1,
        modifier = Modifier.clip(shape).background(bg).padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@Composable
fun LiveBadge() = Pill("Live", VColors.Danger, Color.White, VShapes.Badge)

/**
 * How many schedules are upcoming or being recorded (spec APP-11, .nav-badge); nothing for 0. The ring in the
 * navigation's background colour sets it apart from the icon, or a focused item, behind it.
 */
@Composable
fun SchedulesBadge(count: Int, modifier: Modifier = Modifier) {
    if (count <= 0) return
    Box(
        modifier
            .background(VColors.Surface, CircleShape)
            .padding(2.dp)
            .background(VColors.Primary, CircleShape)
            .defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
            .padding(horizontal = 5.dp)
            .clearAndSetSemantics { contentDescription = "$count upcoming or recording" },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (count > 99) "99+" else "$count",
            color = VColors.PrimaryText,
            style = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold),
            maxLines = 1,
        )
    }
}

/** A navigation icon with the [SchedulesBadge] on its top right corner; the badge doesn't change its size. */
@Composable
fun BadgedNavIcon(icon: ImageVector, tint: Color, badge: Int) {
    Box(Modifier.size(24.dp)) {
        Icon(icon, null, Modifier.size(24.dp), tint = tint)
        SchedulesBadge(
            badge,
            // On the corner; a wide number moves left, as the closed TV drawer cuts off 16 dp past the icon.
            Modifier.layout { measurable, _ ->
                val p = measurable.measure(Constraints())
                layout(0, 0) { p.place(minOf(15.dp.roundToPx(), 39.dp.roundToPx() - p.width), -8.dp.roundToPx()) }
            },
        )
    }
}

/** .rec-dot — pulses unless [pulse] is false (.static). */
@Composable
fun RecDot(pulse: Boolean = true) {
    val alpha = if (pulse) {
        val t = rememberInfiniteTransition(label = "rec")
        t.animateFloat(1f, 0.35f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "rec-alpha").value
    } else {
        1f
    }
    Box(Modifier.size(10.dp).alpha(alpha).clip(CircleShape).background(VColors.Danger))
}

@Composable
fun ProgressBar(fraction: Float, modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(3.dp)
            .clip(VShapes.Badge)
            .background(VColors.Surface2),
    ) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).background(VColors.Primary))
    }
}

/** Current time, ticking so progress bars move. */
@Composable
fun rememberNow(tickMs: Long = 30_000): Instant {
    val now by produceState(Instant.now()) {
        while (true) {
            delay(tickMs)
            value = Instant.now()
        }
    }
    return now
}

/** .chip / .chip-active */
@Composable
fun VChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Box(
        Modifier
            .focusRing(focused, VShapes.Pill, if (selected) VColors.Text else VColors.Primary)
            .heightIn(min = TapSize)
            .clip(VShapes.Pill)
            .background(if (selected) VColors.Primary else Color.Transparent)
            .border(1.dp, if (selected) VColors.Primary else VColors.Border, VShapes.Pill)
            .clickable(interaction, ripple(), role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (selected) VColors.PrimaryText else VColors.Text)
    }
}

@Composable
fun ChannelLogo(url: String?, modifier: Modifier = Modifier, size: Dp = 40.dp) {
    var failed by remember(url) { mutableStateOf(false) }
    Box(
        modifier
            .size(size)
            .clip(VShapes.Radius)
            .background(VColors.Surface2),
        contentAlignment = Alignment.Center,
    ) {
        if (url.isNullOrBlank() || failed) {
            Icon(VIcons.TvFallback, null, Modifier.fillMaxSize(0.6f), tint = VColors.Muted)
        } else {
            AsyncImage(
                model = url,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                onError = { failed = true },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
fun VTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    onSubmit: (() -> Unit)? = null,
    focusRequester: FocusRequester? = null,
    /** Rejects edits whose resulting text fails this check. */
    accept: ((String) -> Boolean)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    // Value-based API on top of TextFieldState. Only values that differ from what this field last
    // reported are pushed back in, so a lagging value never overwrites fast typing.
    val state = rememberTextFieldState(value)
    val currentOnChange by rememberUpdatedState(onValueChange)
    val lastSent = remember { arrayOf(value) }
    LaunchedEffect(value) {
        if (value != lastSent[0]) {
            lastSent[0] = value
            state.setTextAndPlaceCursorAtEnd(value)
        }
    }
    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }.collect {
            if (it != lastSent[0]) {
                lastSent[0] = it
                currentOnChange(it)
            }
        }
    }
    BasicTextField(
        state = state,
        inputTransformation = accept?.let { check ->
            InputTransformation { if (!check(asCharSequence().toString())) revertAllChanges() }
        },
        lineLimits = TextFieldLineLimits.SingleLine,
        textStyle = VType.Body,
        cursorBrush = SolidColor(VColors.Primary),
        keyboardOptions = keyboardOptions,
        onKeyboardAction = onSubmit?.let { submit -> KeyboardActionHandler { submit() } },
        interactionSource = interaction,
        modifier = modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier),
        decorator = { inner ->
            Box(
                Modifier
                    .heightIn(min = TapSize)
                    .clip(VShapes.Radius)
                    .background(VColors.Bg)
                    .border(if (focused) 2.dp else 1.dp, if (focused) VColors.Primary else VColors.Border, VShapes.Radius)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (state.text.isEmpty()) Text(placeholder, color = VColors.Muted, maxLines = 1)
                inner()
            }
        },
    )
}

@Composable
fun PageTitle(text: String, modifier: Modifier = Modifier) =
    Text(text, style = VType.PageTitle, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier)

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) =
    Text(text, style = VType.SectionTitle, modifier = modifier)

@Composable
fun Muted(text: String, modifier: Modifier = Modifier, style: TextStyle = LocalTextStyle.current, maxLines: Int = Int.MAX_VALUE) =
    Text(text, color = VColors.Muted, style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis, modifier = modifier)

@Composable
fun ErrorText(text: String, modifier: Modifier = Modifier, small: Boolean = false) =
    Text(text, color = VColors.Danger, style = if (small) VType.Small else LocalTextStyle.current, modifier = modifier)

@Composable
fun WarnText(text: String, modifier: Modifier = Modifier) =
    Text(text, color = VColors.Warn, style = VType.Small, modifier = modifier)

/** .muted.center */
@Composable
fun CenterMessage(text: String, modifier: Modifier = Modifier) =
    Text(
        text,
        color = VColors.Muted,
        textAlign = TextAlign.Center,
        modifier = modifier.fillMaxWidth().padding(vertical = 24.dp),
    )

/** Video on its way (spec PC-08): the one loading indicator of every player, centred, without text. */
@Composable
fun VideoLoading(modifier: Modifier = Modifier) {
    CircularProgressIndicator(modifier.size(40.dp), color = VColors.Primary, strokeWidth = 4.dp)
}

/** .play-button */
@Composable
fun PlayButton(onClick: () -> Unit, enabled: Boolean, loading: Boolean, contentDescription: String, focusRequester: FocusRequester? = null) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Box(
        Modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .focusRing(focused, CircleShape, VColors.Text)
            .size(72.dp)
            .clip(CircleShape)
            .background(VColors.Primary)
            .alpha(if (enabled) 1f else 0.5f)
            .clickable(interaction, ripple(), enabled = enabled && !loading, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (loading) {
            CircularProgressIndicator(Modifier.size(30.dp), color = Color.White, strokeWidth = 3.dp)
        } else {
            Icon(VIcons.Play, contentDescription, Modifier.size(34.dp), tint = Color.White)
        }
    }
}

/**
 * Requests focus when first composed or re-enabled (autoFocus). Retries for a few frames because the
 * target may not be attached yet, e.g. right after leaving full-screen video.
 */
@Composable
fun AutoFocus(requester: FocusRequester, enabled: Boolean = true) {
    LaunchedEffect(requester, enabled) {
        if (enabled) requester.requestFocusWhenReady()
    }
}

/** Requests focus over the next frames until it sticks; returns false if the target never attached. */
suspend fun FocusRequester.requestFocusWhenReady(): Boolean {
    var focused = 0
    repeat(20) {
        withFrameNanos { }
        if (tryFocus() && ++focused >= 3) return true
    }
    return focused > 0
}

/** Moves focus now; false when it didn't move, e.g. the target isn't on screen (a plain requestFocus() doesn't tell). */
fun FocusRequester.tryFocus(): Boolean = runCatching { requestFocus(FocusDirection.Enter) }.getOrDefault(false)

/**
 * TV: pressing Left out of this group runs [onLeft] instead of moving focus onwards (into the
 * navigation drawer), e.g. to go back from a guide to the list it was opened from (spec CH-06).
 */
fun Modifier.leftExits(enabled: Boolean, onLeft: () -> Unit): Modifier =
    if (!enabled) {
        this
    } else {
        focusProperties {
            onExit = {
                if (requestedFocusDirection == FocusDirection.Left) {
                    cancelFocusChange()
                    onLeft()
                }
            }
        }.focusGroup()
    }
