package app.vraimo.ui.screens

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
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
import app.vraimo.ui.LocalChromeHidden
import app.vraimo.ui.components.ChannelLogo
import app.vraimo.ui.components.Muted
import app.vraimo.ui.components.ProgressBar
import app.vraimo.ui.components.rememberNow
import app.vraimo.ui.common.EpgFailure
import app.vraimo.ui.components.requestFocusWhenReady
import app.vraimo.ui.components.tryFocus
import app.vraimo.ui.theme.LocalIsTv
import app.vraimo.ui.theme.VColors
import app.vraimo.ui.theme.VShapes
import app.vraimo.ui.theme.VType
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.Instant
import kotlin.math.abs

private const val MINUTE_MS = 60_000L
private const val SLOT_MIN = 30
private const val MIN_SPAN_MIN = 6 * 60
private const val MAX_SPAN_MIN = 48 * 60
private val DP_PER_MIN = 4.dp
private val ROW_HEIGHT = 64.dp
/** TV: just high enough for a cell's title, times and progress bar, so at least five channels fit (CH-11). */
private val TV_ROW_HEIGHT = 52.dp
private val HEAD_HEIGHT = 40.dp
/** Half-hour slots built on each side of the visible part of the timeline, so cells are ready before they show. */
private const val MARGIN_SLOTS = 3
/** Focused guide cell: lighter than Surface2 (the on-air highlight), so focus stands out on it too. */
private val FocusedCell = Color(0xFF3A3A44)
/** The selected cell (CH-17): half primary colour, half Surface. */
private val SelectedCell = Color(0xFF55308D)

/**
 * TV: moves focus into the guide when its category is opened (CH-06): to the selected cell (CH-17) when the guide
 * has it, otherwise to the first row's cell on now. The guide it is passed to provides the move.
 */
class GuideEntryFocus {
    internal var move: (suspend () -> Boolean)? = null

    /** Returns whether focus moved, as [requestFocusWhenReady] does. */
    suspend fun request(): Boolean = move?.invoke() ?: false
}

/**
 * A cell of a guide row in the time window: a programme, or "No programme" (programme = null) at the current time
 * when nothing is on (CH-13). [key] identifies it for focus: the programme's start, or null for "No programme".
 */
private class Cell(val programme: EpgProgramme?, val startMs: Long, val endMs: Long, val isNow: Boolean) {
    val key: Long? get() = programme?.startMs
}

/** The cells drawn in the guide's time window, in time order. */
private fun rowCells(programmes: List<EpgProgramme>, windowStart: Long, windowEnd: Long, now: Instant): List<Cell> {
    val nowMs = now.toEpochMilli()
    val cells = programmes.mapNotNull { p ->
        val start = maxOf(p.startMs, windowStart)
        val end = minOf(p.endMs, windowEnd)
        if (end <= start) null else Cell(p, start, end, p.isOn(now))
    }
    if (cells.any { it.isNow }) return cells
    // Nothing on now: from the last programme that ended (or the window's start) to the next one (or the end).
    val start = programmes.filter { it.endMs <= nowMs }.maxOfOrNull { it.endMs }?.coerceAtLeast(windowStart) ?: windowStart
    val end = programmes.firstOrNull { it.startMs > nowMs }?.startMs?.coerceAtMost(windowEnd) ?: windowEnd
    if (end <= start) return cells
    return (cells + Cell(null, start, end, isNow = true)).sortedBy { it.startMs }
}

/** TV: the Up/Down move under way to a row that isn't on screen yet, and the cell it goes to (CH-19). */
private class VerticalMove {
    var job: Job? = null
    var row = 0
    var cell: Cell? = null
}

/** Whether focus is in the guide's cells; read when a focused cell goes away (CH-19). */
private class GridFocus {
    var inside = false
}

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
    /** Channels whose guide data couldn't be loaded, and why (CH-14). */
    epgFailure: EpgFailure?,
    /** The channel list itself is (re)loading, e.g. after switching category. */
    channelsLoading: Boolean,
    /** Called with every channel id when the list arrives (EpgLoader.load). */
    onLoadGuide: (List<Int>) -> Unit,
    /** Whether a cell is the selected one (CH-17): the channel and the programme's start, null for "No programme". */
    isSelected: (Int, String?) -> Boolean,
    /** The selected cell's channel. */
    selectedChannel: Int?,
    /** A programme on now or "No programme" was chosen: select it, or open the selected one (CH-17). */
    onChoose: (Channel, EpgProgramme?) -> Unit,
    /** Long press on a cell on now: open the channel at once (CH-17). */
    onOpen: (Channel) -> Unit,
    /** A programme that isn't on now was chosen: the programme dialog (CH-18). */
    onSelectProgramme: (Channel, EpgProgramme) -> Unit,
    modifier: Modifier = Modifier,
    /** Attached to the first row's cell on now, so the caller can move focus into the guide. */
    firstRowFocus: FocusRequester? = null,
    /** TV: moves focus to the selected cell, or else to the first row's cell on now (CH-06). */
    entryFocus: GuideEntryFocus? = null,
    /** TV browsing (CH-20): a cell got focus (null when focus left the cells), for the preview's text. */
    onBrowse: ((Channel, EpgProgramme?) -> Unit)? = null,
    onBrowseEnd: (() -> Unit)? = null,
    /** TV: Left on a row's first cell (the guide's left edge), e.g. back to the category list (CH-06). Without it
     *  focus would move on to whatever lies left, such as the header's back button. */
    onLeftEdge: (() -> Unit)? = null,
) {
    val tv = LocalIsTv.current
    val channelColumn = if (tv) 220.dp else 128.dp
    val now = rememberNow(MINUTE_MS)
    val nowMs = now.toEpochMilli()
    val windowStart = floorToSlot(nowMs)
    val windowEnd = remember(channels, epg, windowStart) {
        var latest = nowMs + MIN_SPAN_MIN * MINUTE_MS
        channels.forEach { c -> epg[c.id]?.lastOrNull()?.let { latest = maxOf(latest, it.endMs) } }
        minOf(floorToSlot(latest) + SLOT_MIN * MINUTE_MS, windowStart + MAX_SPAN_MIN * MINUTE_MS)
    }
    val trackWidth = minutesToDp(windowEnd - windowStart)
    val hScroll = rememberScrollState()
    val listState = rememberLazyListState()
    // Only the part of the timeline near the screen is built (rows and time axis), in whole half-hour slots, so
    // scrolling sideways recomposes the rows only when it crosses a slot.
    val slotPx = with(LocalDensity.current) { (DP_PER_MIN * SLOT_MIN).toPx() }
    val shownSlots by remember(slotPx) {
        derivedStateOf {
            val viewport = hScroll.viewportSize.takeIf { it > 0 } ?: (slotPx * 8).toInt()
            val first = (hScroll.value / slotPx).toInt() - MARGIN_SLOTS
            val last = ((hScroll.value + viewport) / slotPx).toInt() + 1 + MARGIN_SLOTS
            first to last
        }
    }
    val shownFrom = windowStart + shownSlots.first * SLOT_MIN * MINUTE_MS
    val shownTo = windowStart + shownSlots.second * SLOT_MIN * MINUTE_MS
    val scope = rememberCoroutineScope()

    // CH-16: a different channel list (category change) starts at the top and at the current time. The same
    // list again (back from a channel: the scroll states are saved with the screen) keeps its place (CH-08).
    var shownList by rememberSaveable { mutableStateOf<String?>(null) }

    // CH-08 on TV: the cell that last had focus (a programme by its start time, or null for "No programme"), saved
    // with the screen. Coming back from a channel recreates the guide, and that cell gets focus again, once.
    var focusChannel by rememberSaveable { mutableStateOf<Int?>(null) }
    var focusStart by rememberSaveable { mutableStateOf<Long?>(null) }
    var restorePending by remember { mutableStateOf(tv && focusChannel != null) }

    // One focus requester per cell, by channel and programme start (null = "No programme"), so focus can be
    // moved to a given cell: when returning from a channel, and for Up/Down between programmes.
    val cellFocus = remember { HashMap<Pair<Int, Long?>, FocusRequester>() }
    val requesterFor = { channelId: Int, start: Long? -> cellFocus.getOrPut(channelId to start) { FocusRequester() } }
    // A row's programmes: none when they couldn't be loaded (the row then has a "No programme" cell, CH-14), and
    // null while they are on their way.
    val programmesOf = { id: Int -> epg[id] ?: if (epgFailure != null && id in epgFailure.channels) emptyList() else null }
    // TV Up/Down from a cell (CH-19): from one on now, the cell on now in that row; otherwise the one overlapping
    // this cell that starts closest to it, or else the row's cell nearest in time. Every loaded row has a cell on now.
    val moving = remember { VerticalMove() }
    val moveVertically: ((Int, Cell, Int) -> Boolean)? = if (!tv) null else { from, pressed, dir ->
        // While a move to a row off screen is under way, the next press goes on from that row.
        val pending = moving.job?.isActive == true
        val cell = moving.cell?.takeIf { pending } ?: pressed
        val to = (if (pending) moving.row else from) + dir
        val target = channels.getOrNull(to)
        val cells = target?.let { programmesOf(it.id) }?.let { rowCells(it, windowStart, windowEnd, now) }.orEmpty()
        val pick = when {
            cells.isEmpty() -> null
            cell.isNow -> cells.firstOrNull { it.isNow }
            else -> cells.filter { it.startMs < cell.endMs && it.endMs > cell.startMs }.minByOrNull { abs(it.startMs - cell.startMs) }
                ?: cells.minByOrNull { maxOf(it.startMs - cell.endMs, cell.startMs - it.endMs) }
        }
        if (target == null || pick == null) {
            // Off the list, or that row has no guide data yet: stay here.
            target != null || pending
        } else {
            moving.job?.cancel()
            val requester = requesterFor(target.id, pick.key)
            val onScreen = { listState.layoutInfo.visibleItemsInfo.any { it.index == to } }
            // At once when the row is there, so the next press already starts from it.
            if (!onScreen() || !requester.tryFocus()) {
                moving.row = to
                moving.cell = pick
                moving.job = scope.launch {
                    if (!onScreen()) {
                        val visible = listState.layoutInfo.visibleItemsInfo
                        val first = visible.firstOrNull()?.index ?: 0
                        listState.scrollToItem(if (to < first) to else maxOf(0, to - visible.size + 1))
                    }
                    var tries = 0
                    while (!requester.tryFocus() && tries++ < 20) withFrameNanos { }
                }
            }
            true
        }
    }
    // The focused cell left the guide (its programme ended, or data came in its place): focus the row's cell on now
    // (CH-19). Focus is still inside when this is composed; the cell goes right after.
    val gridFocus = remember { GridFocus() }
    val focusedCellGone = remember(channels, epg, epgFailure, windowStart, windowEnd, now, focusChannel, focusStart) {
        val id = focusChannel?.takeIf { id -> tv && gridFocus.inside && channels.any { it.id == id } }
        val cells = id?.let(programmesOf)?.let { rowCells(it, windowStart, windowEnd, now) }
        cells != null && cells.none { it.key == focusStart }
    }
    LaunchedEffect(focusedCellGone) {
        val id = focusChannel
        if (!focusedCellGone || id == null) return@LaunchedEffect
        val key = rowCells(programmesOf(id).orEmpty(), windowStart, windowEnd, now).firstOrNull { it.isNow }?.key
        // In the grid's scope: recomposing clears the flag, which would cancel it here.
        scope.launch { requesterFor(id, key).requestFocusWhenReady() }
    }

    LaunchedEffect(channels) {
        val ids = channels.joinToString(",") { it.id.toString() }
        if (shownList != null && shownList != ids) {
            listState.scrollToItem(0)
            hScroll.scrollTo(0)
            focusChannel = null
            focusStart = null
            restorePending = false
            // Requesters of the rows that are gone.
            val shown = channels.mapTo(HashSet()) { it.id }
            cellFocus.keys.retainAll { it.first in shown }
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
            // The programme may have left the guide meanwhile (it ended); the row's cell on now takes its place.
            val cells = rowCells(programmesOf(channelId).orEmpty(), windowStart, windowEnd, now)
            val start = focusStart?.takeIf { s -> cells.any { it.key == s } } ?: cells.firstOrNull { it.isNow }?.key
            if (listState.layoutInfo.visibleItemsInfo.none { it.index == index }) listState.scrollToItem(index)
            requesterFor(channelId, start).requestFocusWhenReady()
        }
        restorePending = false
    }
    // CH-06: entering the guide focuses the selected cell when this list has it, else the first row's cell on now.
    val ownFirstRow = remember { FocusRequester() }
    val firstRow = firstRowFocus ?: ownFirstRow
    SideEffect {
        entryFocus?.move = move@{
            // A new list first goes back to the top (CH-16, the effect below); move only after that.
            val ids = channels.joinToString(",") { it.id.toString() }
            snapshotFlow { shownList }.first { it == ids }
            val index = channels.indexOfFirst { it.id == selectedChannel }
            val cell = channels.getOrNull(index)?.let { c ->
                programmesOf(c.id)?.let { rowCells(it, windowStart, windowEnd, now) }
                    ?.firstOrNull { it.isNow && isSelected(c.id, it.programme?.start) }
            }
            if (cell == null) {
                if (listState.layoutInfo.visibleItemsInfo.none { it.index == 0 }) listState.scrollToItem(0)
                return@move firstRow.requestFocusWhenReady()
            }
            if (listState.layoutInfo.visibleItemsInfo.none { it.index == index }) listState.scrollToItem(index)
            requesterFor(channels[index].id, cell.key).requestFocusWhenReady()
        }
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
                        val slotMs = SLOT_MIN * MINUTE_MS
                        var t = maxOf(windowStart, shownFrom)
                        // The day shows at the window's first label and wherever a new day starts.
                        var lastDay = if (t > windowStart) formatShortDay(Instant.ofEpochMilli(t - slotMs)) else ""
                        while (t < minOf(windowEnd, shownTo)) {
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

            Box(
                Modifier.fillMaxSize().onFocusChanged {
                    gridFocus.inside = it.hasFocus
                    if (!it.hasFocus) onBrowseEnd?.invoke()
                },
            ) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                itemsIndexed(channels, key = { _, c -> c.id }) { i, c ->
                    GuideRow(
                        channel = c,
                        focusRequester = if (i == 0) firstRow else null,
                        requesterFor = { start -> requesterFor(c.id, start) },
                        onVertical = moveVertically?.let { move -> { cell: Cell, dir: Int -> move(i, cell, dir) } },
                        onCellFocused = { start, programme ->
                            focusChannel = c.id
                            focusStart = start
                            onBrowse?.invoke(c, programme)
                        },
                        programmes = programmesOf(c.id),
                        failed = c.id !in epg,
                        windowStart = windowStart,
                        windowEnd = windowEnd,
                        shownFrom = shownFrom,
                        shownTo = shownTo,
                        trackWidth = trackWidth,
                        channelColumn = channelColumn,
                        hScroll = hScroll,
                        now = now,
                        isSelected = isSelected,
                        onLeftEdge = onLeftEdge,
                        onChoose = onChoose,
                        onOpen = onOpen,
                        onSelectProgramme = onSelectProgramme,
                    )
                }
            }
            // The current time: one line over every row, following the shared sideways scroll without recomposing.
            Box(Modifier.fillMaxSize().padding(start = channelColumn).clipToBounds()) {
                val x = minutesToDp(nowMs - windowStart)
                Box(
                    Modifier
                        .offset { IntOffset(x.roundToPx() - hScroll.value, 0) }
                        .width(2.dp)
                        .fillMaxHeight()
                        .background(VColors.Danger),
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
        } else if (epgFailure != null) {
            // Only a notice: the rows can still be used, and loading is tried again by itself (CH-14).
            Text(
                "Could not load the guide: ${epgFailure.message}",
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 27.dp, start = 16.dp, end = 16.dp)
                    .clip(VShapes.Pill)
                    .background(VColors.Surface2)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                color = VColors.Danger,
                style = VType.Small,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun GuideRow(
    channel: Channel,
    /** Attached to this row's cell on now (the first row's, so the caller can move focus into the guide). */
    focusRequester: FocusRequester?,
    /** The focus requester of this row's cell for a programme start, or null for "No programme". */
    requesterFor: (Long?) -> FocusRequester,
    /** TV: Up (-1) or Down (+1) pressed on a cell; true when it moved the focus. */
    onVertical: ((Cell, Int) -> Boolean)?,
    /** A cell in this row got focus: the programme's start time and the programme, or nulls for "No programme". */
    onCellFocused: (Long?, EpgProgramme?) -> Unit,
    programmes: List<EpgProgramme>?,
    /** [programmes] is empty because they couldn't be loaded (CH-14). */
    failed: Boolean,
    windowStart: Long,
    windowEnd: Long,
    /** The part of the timeline to build cells for (near the screen). */
    shownFrom: Long,
    shownTo: Long,
    trackWidth: Dp,
    channelColumn: Dp,
    hScroll: ScrollState,
    now: Instant,
    isSelected: (Int, String?) -> Boolean,
    onLeftEdge: (() -> Unit)?,
    onChoose: (Channel, EpgProgramme?) -> Unit,
    onOpen: (Channel) -> Unit,
    onSelectProgramme: (Channel, EpgProgramme) -> Unit,
) {
    Row(Modifier.fillMaxWidth().height(if (LocalIsTv.current) TV_ROW_HEIGHT else ROW_HEIGHT).padding(vertical = 2.dp)) {
        // The channel only labels the row: it can't be chosen or focused (CH-11).
        Box(
            Modifier.width(channelColumn).fillMaxHeight().padding(end = 2.dp)
                .drawBehind { drawCell(VColors.Surface, 1.dp, VColors.Border) }
                .padding(horizontal = 8.dp, vertical = 4.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                ChannelLogo(channel.logo, size = 32.dp)
                Text(channel.name, style = VType.Small, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Box(Modifier.weight(1f).fillMaxHeight().horizontalScroll(hScroll)) {
            Box(Modifier.width(trackWidth).fillMaxHeight()) {
                if (programmes == null) {
                    Box(Modifier.fillMaxWidth().fillMaxHeight().padding(vertical = 8.dp).clip(VShapes.Radius).background(VColors.Surface))
                } else {
                    val cells = remember(programmes, windowStart, windowEnd, now) { rowCells(programmes, windowStart, windowEnd, now) }
                    // The cells near the screen, one more on each side (so Left/Right always has a cell to move to,
                    // however long the programmes), and the cell on now (focus targets for Up/Down and the caller).
                    val firstShown = cells.indexOfFirst { it.endMs > shownFrom }.let { if (it < 0) cells.size else it }
                    val lastShown = cells.indexOfLast { it.startMs < shownTo }
                    val shown = maxOf(0, firstShown - 1)..minOf(cells.lastIndex, lastShown + 1)
                    cells.forEachIndexed { index, cell ->
                        if (index !in shown && !cell.isNow) return@forEachIndexed
                        val p = cell.programme
                        key(cell.startMs) {
                        GuideCell(
                            // CH-17/CH-18: on now selects (then opens); a later programme shows the dialog.
                            onClick = { if (cell.isNow) onChoose(channel, p) else if (p != null) onSelectProgramme(channel, p) },
                            onLongClick = if (cell.isNow) ({ onOpen(channel) }) else null,
                            onFocused = { onCellFocused(cell.key, p) },
                            focusKey = cell.key,
                            focusRequester = requesterFor(cell.key),
                            highlighted = cell.isNow && p != null,
                            selected = cell.isNow && isSelected(channel.id, p?.start),
                            modifier = Modifier
                                .then(if (cell.isNow && focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                                .then(
                                    if (onVertical == null) Modifier else Modifier.onPreviewKeyEvent { e ->
                                        val dir = when (e.key) {
                                            Key.DirectionUp -> -1
                                            Key.DirectionDown -> 1
                                            else -> 0
                                        }
                                        dir != 0 && e.type == KeyEventType.KeyDown && onVertical(cell, dir)
                                    },
                                )
                                .then(
                                    if (index != 0 || onLeftEdge == null) Modifier else Modifier.onPreviewKeyEvent { e ->
                                        val left = e.key == Key.DirectionLeft && e.type == KeyEventType.KeyDown
                                        if (left) onLeftEdge()
                                        left
                                    },
                                )
                                .offset(x = minutesToDp(cell.startMs - windowStart))
                                .width(maxOf(minutesToDp(cell.endMs - cell.startMs) - 2.dp, 2.dp))
                                .fillMaxHeight(),
                        ) {
                            if (p == null) {
                                Muted("No programme", style = VType.Small, maxLines = 1)
                                if (programmes.isEmpty()) Muted(if (failed) "Guide data not loaded" else "No guide data", style = VType.Badge, maxLines = 1)
                            } else {
                                Text(p.title, style = VType.Small.merge(VType.Strong), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Muted("${formatTime(Instant.ofEpochMilli(p.startMs))} – ${formatTime(Instant.ofEpochMilli(p.endMs))}", style = VType.Badge, maxLines = 1)
                                if (cell.isNow) ProgressBar(progressFraction(p, now), Modifier.padding(top = 2.dp))
                            }
                        }
                        }
                    }
                }
            }
        }
    }
}

/** A focusable, clickable guide cell (channel or programme). */
@Composable
private fun GuideCell(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onFocused: () -> Unit = {},
    /** What the cell shows: [onFocused] is called again when it changes under the focus. */
    focusKey: Long? = null,
    focusRequester: FocusRequester? = null,
    highlighted: Boolean = false,
    /** The cell the preview plays (CH-17). */
    selected: Boolean = false,
    content: @Composable () -> Unit,
) {
    val tv = LocalIsTv.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    LaunchedEffect(focused, focusKey) { if (focused) onFocused() }
    val fill = when {
        focused -> FocusedCell
        selected -> SelectedCell
        highlighted -> VColors.Surface2
        else -> VColors.Surface
    }
    // No zoom: cells are packed edge to edge, so a focused one would grow under its neighbours and the channel
    // column. A thicker border and a lighter background mark focus.
    val stroke = when {
        focused -> if (tv) 3.dp else 2.dp
        else -> 1.dp
    }
    val strokeColor = if (focused || highlighted || selected) VColors.Primary else VColors.Border
    Box(
        modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            // Background and border in one drawing step: there are many cells.
            .drawBehind { drawCell(fill, stroke, strokeColor) }
            // TV has no touch, so no ripple (and nothing to clip it to the rounded corners).
            .then(if (tv) Modifier else Modifier.clip(VShapes.Radius))
            .combinedClickable(interaction, if (tv) null else ripple(), role = Role.Button, onLongClick = onLongClick, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = if (tv) 2.dp else 4.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) { content() }
    }
}

/** A guide cell's rounded background and border (VShapes.Radius), drawn directly. */
private fun DrawScope.drawCell(fill: Color, stroke: Dp, strokeColor: Color) {
    val r = CELL_RADIUS.toPx()
    val w = stroke.toPx()
    drawRoundRect(fill, cornerRadius = CornerRadius(r))
    drawRoundRect(
        strokeColor,
        topLeft = Offset(w / 2, w / 2),
        size = Size(size.width - w, size.height - w),
        cornerRadius = CornerRadius(maxOf(r - w / 2, 0f)),
        style = Stroke(w),
    )
}

private val CELL_RADIUS = 6.dp
