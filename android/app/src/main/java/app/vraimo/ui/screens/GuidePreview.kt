package app.vraimo.ui.screens

import app.vraimo.ui.components.VideoLoading
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.vraimo.data.ImdbRating
import app.vraimo.data.formatTime
import app.vraimo.data.progressFraction
import app.vraimo.player.PlayerSurface
import app.vraimo.ui.common.GuidePreviewModel
import app.vraimo.ui.components.BtnStyle
import app.vraimo.ui.components.ChannelLogo
import app.vraimo.ui.components.ConfirmDialog
import app.vraimo.ui.components.DialogSummary
import app.vraimo.ui.components.Muted
import app.vraimo.ui.components.ProgressBar
import app.vraimo.ui.components.rememberNow
import app.vraimo.ui.theme.LocalIsTv
import app.vraimo.ui.theme.VColors
import app.vraimo.ui.theme.VShapes
import app.vraimo.ui.theme.VType
import java.util.Locale

/**
 * The guide's preview area (spec CH-20): a small live player for the selected cell's channel on the left and the
 * programme on the right. Always the same height, so the grid below never moves. The player stops and its viewer
 * is parked while the guide is in the background or left, and starts again when it is back (CH-21).
 * Tapping the player or the title opens the selected channel ([onOpen]); taps only, so TV focus never lands here.
 */
@Composable
fun GuidePreview(model: GuidePreviewModel, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val tv = LocalIsTv.current
    val now = rememberNow(60_000)
    LifecycleEventEffect(Lifecycle.Event.ON_START) { model.resume() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { model.pause() }

    val selection = model.selection
    Row(
        modifier.fillMaxWidth().height(if (tv) 124.dp else 120.dp).padding(bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(if (tv) 16.dp else 12.dp),
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .aspectRatio(16f / 9f)
                .clip(VShapes.Radius)
                .background(Color.Black)
                .border(1.dp, VColors.Border, VShapes.Radius)
                .then(
                    if (selection != null && model.message == null) Modifier.pointerInput(onOpen) { detectTapGestures { onOpen() } }
                    else Modifier,
                ),
            contentAlignment = Alignment.Center,
        ) {
            val message = model.message
            // One loading indicator from starting until the picture shows (PC-08).
            when {
                model.session != null && message == null ->
                    PlayerSurface(model.controller, Modifier.fillMaxSize(), loading = model.starting)
                model.starting -> VideoLoading()
                else -> {
                    val text = message ?: if (selection == null) "Select a programme to preview it" else ""
                    Muted(
                        text,
                        Modifier.padding(8.dp),
                        style = VType.Small.merge(androidx.compose.ui.text.TextStyle(textAlign = TextAlign.Center)),
                    )
                }
            }
        }
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // While browsing on TV the text follows the focused cell; the player stays on the selection (CH-20).
            val info = model.shownInfo
            if (info != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ChannelLogo(info.channel.logo, size = 24.dp)
                    // TV: the times share this line, leaving room for the description in the low preview.
                    val times = info.programme?.takeIf { tv }?.let { "· ${formatTime(it.start)} – ${formatTime(it.end)}" }.orEmpty()
                    Muted(info.channel.name, Modifier.weight(1f, fill = false), style = VType.Small, maxLines = 1)
                    if (times.isNotEmpty()) Muted(times, style = VType.Small, maxLines = 1)
                }
                val p = info.programme
                // The IMDb rating follows the title and always fits: the title is shortened first (CH-20).
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        p?.title ?: "No programme",
                        Modifier
                            .weight(1f, fill = false)
                            .alignByBaseline()
                            .pointerInput(onOpen) { detectTapGestures { onOpen() } },
                        style = (if (tv) VType.SectionTitle else VType.Body).merge(VType.Strong),
                        color = if (p == null) VColors.Muted else VColors.Text,
                        maxLines = if (tv) 1 else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    p?.imdb?.let { ImdbBadge(it, Modifier.alignByBaseline()) }
                }
                if (p != null) {
                    if (!tv) Muted("${formatTime(p.start)} – ${formatTime(p.end)}", style = VType.Small, maxLines = 1)
                    if (p.isOn(now)) ProgressBar(progressFraction(p.start, p.end, now), Modifier.widthIn(max = 240.dp))
                    if (p.description.isNotBlank()) {
                        Text(p.description, style = VType.Small, color = VColors.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }

    model.busy?.let { info ->
        val name = selection?.channel?.name.orEmpty()
        ConfirmDialog(
            title = "Take over live TV?",
            confirmLabel = "Take over",
            confirmStyle = BtnStyle.Primary,
            onDismiss = { model.busy = null },
            onConfirm = {
                model.busy = null
                model.start(takeover = true)
            },
        ) {
            DialogSummary(info.channelName, small = "Being watched on ${plural(info.viewers, "other device")}")
            Muted(
                "Only one channel can be streamed at a time. Watching $name stops ${info.channelName} for " +
                    if (info.viewers == 1) "the other viewer." else "the other viewers.",
            )
        }
    }
}

private val ImdbStar = Color(0xFFF5C518)

/** "★ 7.8 IMDb" beside the preview's title (CH-20). Not focusable. */
@Composable
private fun ImdbBadge(imdb: ImdbRating, modifier: Modifier = Modifier) {
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(color = ImdbStar)) { append("★ ") }
            append(String.format(Locale.US, "%.1f", imdb.rating))
            withStyle(SpanStyle(color = VColors.Muted)) { append(" IMDb") }
        },
        modifier,
        style = VType.Small.merge(VType.Strong),
        color = VColors.Text,
        maxLines = 1,
        softWrap = false,
    )
}
