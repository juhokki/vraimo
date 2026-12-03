package app.vraimo.ui.screens

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.vraimo.data.Channel
import app.vraimo.data.EpgProgramme
import app.vraimo.data.formatShortDay
import app.vraimo.data.formatTime
import app.vraimo.data.progressFraction
import app.vraimo.data.toInstant
import app.vraimo.ui.components.BtnStyle
import app.vraimo.ui.components.ChannelLogo
import app.vraimo.ui.components.Muted
import app.vraimo.ui.components.ProgressBar
import app.vraimo.ui.components.VButton
import app.vraimo.ui.components.focusRing
import app.vraimo.ui.components.rememberNow
import app.vraimo.ui.theme.LocalIsTv
import app.vraimo.ui.theme.VColors
import app.vraimo.ui.theme.VShapes
import app.vraimo.ui.theme.VType
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.time.Instant

private const val MINUTE_MS = 60_000L
private const val SLOT_MIN = 30
private const val MIN_SPAN_MIN = 6 * 60
private const val MAX_SPAN_MIN = 48 * 60
private val DP_PER_MIN = 4.dp
private val ROW_HEIGHT = 64.dp
private val HEAD_HEIGHT = 40.dp

/** Rows beyond the visible ones whose guide data is fetched ahead. */
private const val PREFETCH_ROWS = 4

private fun floorToSlot(ms: Long) = ms / (SLOT_MIN * MINUTE_MS) * SLOT_MIN * MINUTE_MS
private fun minutesToDp(ms: Long): Dp = DP_PER_MIN * (ms / MINUTE_MS.toFloat())

/**
 * Programme guide grid (spec CH-11–CH-17): channels as rows with a fixed first column, and a timeline
 * from the current half hour. Every row shares one horizontal scroll position.
 */
@Composable
fun EpgGrid(
    channels: List<Channel>,
    epg: Map<Int, List<EpgProgramme>>,
    /** Visible rows are waiting for their first guide data. */
    epgLoading: Boolean,
    /** The channel list itself is (re)loading, e.g. after switching category. */
    channelsLoading: Boolean,
    onVisible: (List<Int>) -> Unit,
    onOpenChannel: (Int) -> Unit,
    onSelectProgramme: (Channel, EpgProgramme) -> Unit,
    /** Attached to the first row's channel cell, so the caller can move focus into the guide. */
    firstRowFocus: FocusRequester? = null,
    modifier: Modifier = Modifier,
) {
    val tv = LocalIsTv.current
    val channelColumn = if (tv) 220.dp else 128.dp
    val now = rememberNow(MINUTE_MS)
    val nowMs = now.toEpochMilli()
    val windowStart = floorToSlot(nowMs)
    val windowEnd = remember(channels, epg, windowStart) {
        var latest = nowMs + MIN_SPAN_MIN * MINUTE_MS
        channels.forEach { c -> epg[c.id]?.lastOrNull()?.let { latest = maxOf(latest, it.end.toInstant().toEpochMilli()) } }
        minOf(floorToSlot(latest) + SLOT_MIN * MINUTE_MS, windowStart + MAX_SPAN_MIN * MINUTE_MS)
    }
    val trackWidth = minutesToDp(windowEnd - windowStart)
    val hScroll = rememberScrollState()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    // CH-16: a new channel list starts at the top and at the current time.
    LaunchedEffect(channels) {
        listState.scrollToItem(0)
        hScroll.scrollTo(0)
    }
    // CH-14: guide data for the visible rows (plus a few ahead).
    LaunchedEffect(listState, channels) {
        val index = channels.withIndex().associate { (i, c) -> c.id to i }
        snapshotFlow {
            val visible = listState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? Int }
            val last = visible.lastOrNull()?.let { index[it] } ?: return@snapshotFlow visible
            visible + channels.subList(last + 1, minOf(channels.size, last + 1 + PREFETCH_ROWS)).map { it.id }
        }.distinctUntilChanged().collect(onVisible)
    }

    Box(modifier) {
        Column(Modifier.fillMaxSize()) {
            // Time axis: "Now" in the corner, 30-minute labels with the day at each new day.
            Row(Modifier.fillMaxWidth().height(HEAD_HEIGHT), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(channelColumn), contentAlignment = Alignment.CenterStart) {
                    VButton({ scope.launch { hScroll.animateScrollTo(0) } }, style = BtnStyle.Ghost) { Text("Now", color = VColors.Primary) }
                }
                Box(Modifier.weight(1f).fillMaxHeight().horizontalScroll(hScroll)) {
                    Box(Modifier.width(trackWidth).fillMaxHeight()) {
                        var lastDay = ""
                        var t = windowStart
                        while (t < windowEnd) {
                            val instant = Instant.ofEpochMilli(t)
                            val day = formatShortDay(instant)
                            Column(Modifier.offset(x = minutesToDp(t - windowStart)).padding(start = 4.dp).align(Alignment.BottomStart)) {
                                if (day != lastDay) Text(day, style = VType.Badge, color = VColors.Primary, maxLines = 1)
                                Muted(formatTime(instant), style = VType.Small, maxLines = 1)
                            }
                            lastDay = day
                            t += SLOT_MIN * MINUTE_MS
                        }
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(VColors.Border))

            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                itemsIndexed(channels, key = { _, c -> c.id }) { i, c ->
                    GuideRow(
                        channel = c,
                        focusRequester = if (i == 0) firstRowFocus else null,
                        programmes = epg[c.id],
                        windowStart = windowStart,
                        windowEnd = windowEnd,
                        trackWidth = trackWidth,
                        channelColumn = channelColumn,
                        hScroll = hScroll,
                        now = now,
                        onOpenChannel = onOpenChannel,
                        onSelectProgramme = onSelectProgramme,
                    )
                }
            }
        }

        if (channelsLoading || epgLoading) {
            Row(
                Modifier
                    .align(Alignment.Center)
                    .clip(VShapes.Pill)
                    .background(VColors.Surface2)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.width(16.dp).height(16.dp), strokeWidth = 2.dp)
                Text(if (channelsLoading) "Loading channels…" else "Loading guide…", style = VType.Small)
            }
        }
    }
}

@Composable
private fun GuideRow(
    channel: Channel,
    focusRequester: FocusRequester?,
    programmes: List<EpgProgramme>?,
    windowStart: Long,
    windowEnd: Long,
    trackWidth: Dp,
    channelColumn: Dp,
    hScroll: ScrollState,
    now: Instant,
    onOpenChannel: (Int) -> Unit,
    onSelectProgramme: (Channel, EpgProgramme) -> Unit,
) {
    Row(Modifier.fillMaxWidth().height(ROW_HEIGHT).padding(vertical = 2.dp)) {
        GuideCell(
            onClick = { onOpenChannel(channel.id) },
            modifier = Modifier.width(channelColumn).fillMaxHeight().padding(end = 2.dp)
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                ChannelLogo(channel.logo, size = 32.dp)
                Text(channel.name, style = VType.Small, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Box(Modifier.weight(1f).fillMaxHeight().horizontalScroll(hScroll)) {
            Box(Modifier.width(trackWidth).fillMaxHeight()) {
                when {
                    programmes == null -> Box(
                        Modifier.fillMaxWidth().fillMaxHeight().padding(vertical = 8.dp).clip(VShapes.Radius).background(VColors.Surface),
                    )
                    programmes.isEmpty() -> Muted(
                        "No guide data",
                        style = VType.Small,
                        modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
                    )
                    else -> programmes.forEach { p ->
                        val start = maxOf(p.start.toInstant().toEpochMilli(), windowStart)
                        val end = minOf(p.end.toInstant().toEpochMilli(), windowEnd)
                        if (end <= start) return@forEach
                        val isNow = p.isOn(now)
                        GuideCell(
                            onClick = { if (isNow) onOpenChannel(channel.id) else onSelectProgramme(channel, p) },
                            highlighted = isNow,
                            modifier = Modifier
                                .offset(x = minutesToDp(start - windowStart))
                                .width(maxOf(minutesToDp(end - start) - 2.dp, 2.dp))
                                .fillMaxHeight(),
                        ) {
                            Text(p.title, style = VType.Small.merge(VType.Strong), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Muted("${formatTime(p.start)} – ${formatTime(p.end)}", style = VType.Badge, maxLines = 1)
                            if (isNow) ProgressBar(progressFraction(p.start, p.end, now), Modifier.padding(top = 2.dp))
                        }
                    }
                }
                // The current time.
                Box(
                    Modifier
                        .offset(x = minutesToDp(now.toEpochMilli() - windowStart))
                        .width(2.dp)
                        .fillMaxHeight()
                        .background(VColors.Danger),
                )
            }
        }
    }
}

/** A focusable, clickable guide cell (channel or programme). */
@Composable
private fun GuideCell(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    content: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Box(
        modifier
            .focusRing(focused, VShapes.Radius)
            .clip(VShapes.Radius)
            .background(if (highlighted) VColors.Surface2 else VColors.Surface)
            .border(1.dp, if (highlighted) VColors.Primary else VColors.Border, VShapes.Radius)
            .clickable(interaction, ripple(), role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) { content() }
    }
}
