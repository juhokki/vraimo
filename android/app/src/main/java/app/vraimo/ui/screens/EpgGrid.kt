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
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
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
import app.vraimo.ui.LocalChromeHidden
import app.vraimo.ui.components.ChannelLogo
import app.vraimo.ui.components.Muted
import app.vraimo.ui.components.ProgressBar
import app.vraimo.ui.components.focusRing
import app.vraimo.ui.components.rememberNow
import app.vraimo.ui.components.requestFocusWhenReady
import app.vraimo.ui.theme.LocalIsTv
import app.vraimo.ui.theme.VColors
import app.vraimo.ui.theme.VShapes
import app.vraimo.ui.theme.VType
import kotlinx.coroutines.launch
import java.time.Instant
import kotlin.math.abs

private const val MINUTE_MS = 60_000L
private const val SLOT_MIN = 30
private const val MIN_SPAN_MIN = 6 * 60
private const val MAX_SPAN_MIN = 48 * 60
private val DP_PER_MIN = 4.dp
private val ROW_HEIGHT = 64.dp
private val HEAD_HEIGHT = 40.dp
/** Focused guide cell: lighter than Surface2 (the on-air highlight), so focus stands out on it too. */
private val FocusedCell = Color(0xFF3A3A44)

/** Rows beyond the visible ones whose guide data is fetched ahead. */

private fun EpgProgramme.startMs() = start.toInstant().toEpochMilli()
private fun EpgProgramme.endMs() = end.toInstant().toEpochMilli()

/** The programmes drawn in the guide's time window (the others get no cell). */
private fun shownProgrammes(programmes: List<EpgProgramme>, windowStart: Long, windowEnd: Long) =
    programmes.filter { maxOf(it.startMs(), windowStart) < minOf(it.endMs(), windowEnd) }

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
    /** The top rows are waiting for their first guide data. */
    epgLoading: Boolean,
    /** The channel list itself is (re)loading, e.g. after switching category. */
    channelsLoading: Boolean,
    /** Called with every channel id when the list arrives (EpgLoader.load). */
    onLoadGuide: (List<Int>) -> Unit,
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

    // CH-16: a different channel list (category change) starts at the top and at the current time. The same
    // list again (back from a channel: the scroll states are saved with the screen) keeps its place (CH-08).
    var shownList by rememberSaveable { mutableStateOf<String?>(null) }

    // CH-08 on TV: the cell that last had focus (a channel, or a programme by its start time), saved with the
    // screen. Coming back from a channel recreates the guide, and that cell gets focus again, once.
    var focusChannel by rememberSaveable { mutableStateOf<Int?>(null) }
    var focusStart by rememberSaveable { mutableStateOf<Long?>(null) }
    var restorePending by remember { mutableStateOf(tv && focusChannel != null) }

    // One focus requester per cell, by channel and programme start (null = the channel cell), so focus can be
    // moved to a given cell: when returning from a channel, and for Up/Down between programmes.
    val cellFocus = remember { HashMap<Pair<Int, Long?>, FocusRequester>() }
    val requesterFor = { channelId: Int, start: Long? -> cellFocus.getOrPut(channelId to start) { FocusRequester() } }
    // Focus a cell in row [index], scrolling the row on screen first if it isn't composed.
    val focusCell = { index: Int, channelId: Int, start: Long? ->
        scope.launch {
            val visible = listState.layoutInfo.visibleItemsInfo
            if (visible.none { it.index == index }) {
                val first = visible.firstOrNull()?.index ?: 0
                listState.scrollToItem(if (index < first) index else maxOf(0, index - visible.size + 1))
            }
            requesterFor(channelId, start).requestFocusWhenReady()
        }
    }
    // TV Up/Down from a programme: from one on air, the programme on air in that row; otherwise the one
    // overlapping this programme that starts closest to it. Nothing fits: that row's channel, which leaves the
    // timeline where it is.
    val moveVertically: ((Int, EpgProgramme, Int) -> Boolean)? = if (!tv) null else { from, p, dir ->
        val to = from + dir
        if (to !in channels.indices) {
            false
        } else {
            val target = channels[to]
            val shown = shownProgrammes(epg[target.id].orEmpty(), windowStart, windowEnd)
            val pStart = p.startMs()
            val pEnd = p.endMs()
            val pick = if (p.isOn(now)) {
                shown.firstOrNull { it.isOn(now) }
            } else {
                shown.filter { it.startMs() < pEnd && it.endMs() > pStart }.minByOrNull { abs(it.startMs() - pStart) }
            }
            focusCell(to, target.id, pick?.startMs())
            true
        }
    }

    LaunchedEffect(channels) {
        val ids = channels.joinToString(",") { it.id.toString() }
        if (shownList != null && shownList != ids) {
            listState.scrollToItem(0)
            hScroll.scrollTo(0)
            focusChannel = null
            focusStart = null
            restorePending = false
        }
        shownList = ids
    }
    // While the channel's full-screen video is leaving, the shell's navigation is still hidden; showing it
    // again moves the whole screen (TvShell's movable host), which drops focus. So restore once it is back.
    val chromeHidden = LocalChromeHidden.current.value
    LaunchedEffect(restorePending, channels, chromeHidden) {
        if (!restorePending || chromeHidden) return@LaunchedEffect
        val index = channels.indexOfFirst { it.id == focusChannel }
        if (index >= 0) {
            val channelId = channels[index].id
            // The programme may have left the guide meanwhile (it ended); its channel takes its place.
            val start = focusStart?.takeIf { s ->
                shownProgrammes(epg[channelId].orEmpty(), windowStart, windowEnd).any { it.startMs() == s }
            }
            if (listState.layoutInfo.visibleItemsInfo.none { it.index == index }) listState.scrollToItem(index)
            requesterFor(channelId, start).requestFocusWhenReady()
        }
        restorePending = false
    }
    // CH-14: guide data for the whole list as soon as it arrives.
    LaunchedEffect(channels) { onLoadGuide(channels.map { it.id }) }

    Box(modifier) {
        Column(Modifier.fillMaxSize()) {
            // Time axis: 30-minute labels with the day at each new day, after an empty corner over the channels.
            Row(Modifier.fillMaxWidth().height(HEAD_HEIGHT), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(channelColumn))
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
                        requesterFor = { start -> requesterFor(c.id, start) },
                        onVertical = moveVertically?.let { move -> { p: EpgProgramme, dir: Int -> move(i, p, dir) } },
                        onCellFocused = { start ->
                            focusChannel = c.id
                            focusStart = start
                        },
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
    /** The focus requester of this row's cell for a programme start, or null for the channel cell. */
    requesterFor: (Long?) -> FocusRequester,
    /** TV: Up (-1) or Down (+1) pressed on a programme; true when it moved the focus. */
    onVertical: ((EpgProgramme, Int) -> Boolean)?,
    /** A cell in this row got focus: the programme's start time, or null for the channel cell. */
    onCellFocused: (Long?) -> Unit,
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
            onFocused = { onCellFocused(null) },
            focusRequester = requesterFor(null),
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
                        val programmeStart = p.start.toInstant().toEpochMilli()
                        GuideCell(
                            onClick = { if (isNow) onOpenChannel(channel.id) else onSelectProgramme(channel, p) },
                            onFocused = { onCellFocused(programmeStart) },
                            focusRequester = requesterFor(programmeStart),
                            highlighted = isNow,
                            modifier = Modifier
                                .then(
                                    if (onVertical == null) Modifier else Modifier.onPreviewKeyEvent { e ->
                                        val dir = when (e.key) {
                                            Key.DirectionUp -> -1
                                            Key.DirectionDown -> 1
                                            else -> 0
                                        }
                                        dir != 0 && e.type == KeyEventType.KeyDown && onVertical(p, dir)
                                    },
                                )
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
    onFocused: () -> Unit = {},
    focusRequester: FocusRequester? = null,
    highlighted: Boolean = false,
    content: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    LaunchedEffect(focused) { if (focused) onFocused() }
    Box(
        modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            // No zoom: cells are packed edge to edge, so a focused one would grow under its neighbours
            // and the channel column. The border and a lighter background mark focus.
            .focusRing(focused, VShapes.Radius, grow = false)
            .clip(VShapes.Radius)
            .background(
                when {
                    focused -> FocusedCell
                    highlighted -> VColors.Surface2
                    else -> VColors.Surface
                },
            )
            .border(1.dp, if (highlighted) VColors.Primary else VColors.Border, VShapes.Radius)
            .clickable(interaction, ripple(), role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) { content() }
    }
}
