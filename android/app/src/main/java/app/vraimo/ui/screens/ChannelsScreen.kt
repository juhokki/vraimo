package app.vraimo.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import app.vraimo.ui.components.requestFocusWhenReady
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vraimo.data.Channel
import app.vraimo.data.NowNext
import app.vraimo.data.formatTime
import app.vraimo.data.progressFraction
import app.vraimo.ui.LocalScreenPadding
import app.vraimo.ui.common.ChannelsViewModel
import app.vraimo.ui.common.vraimoViewModel
import app.vraimo.ui.components.CenterMessage
import app.vraimo.ui.components.ChannelLogo
import app.vraimo.ui.components.ErrorText
import app.vraimo.ui.components.IconButtonV
import app.vraimo.ui.components.Muted
import app.vraimo.ui.components.ProgressBar
import app.vraimo.ui.components.SelectDialog
import app.vraimo.ui.components.VButton
import app.vraimo.ui.components.VCard
import app.vraimo.ui.components.VTextField
import app.vraimo.ui.components.rememberNow
import app.vraimo.ui.theme.LocalIsTv
import app.vraimo.ui.theme.VColors
import app.vraimo.ui.theme.VIcons
import app.vraimo.ui.theme.VType
import kotlinx.coroutines.flow.distinctUntilChanged
import java.time.Instant

/** Rows beyond the visible ones whose now/next is fetched ahead (web: 200px rootMargin). */
private const val PREFETCH_ROWS = 4

@Composable
fun ChannelsScreen(onOpenChannel: (Int) -> Unit) {
    val vm = vraimoViewModel { _, api -> ChannelsViewModel(api) }
    val categories by vm.categories.state.collectAsStateWithLifecycle()
    val channels by vm.channels.state.collectAsStateWithLifecycle()
    val nowNext by vm.nowNext.data.collectAsStateWithLifecycle()
    val categoryId by vm.category.collectAsStateWithLifecycle()
    val search by vm.search.collectAsStateWithLifecycle()
    val tv = LocalIsTv.current
    val padding = LocalScreenPadding.current
    val dir = LocalLayoutDirection.current
    val now = rememberNow()
    var choosingCategory by remember { mutableStateOf(false) }
    // TV: start in the channel list rather than the navigation drawer.
    val firstRowFocus = remember { FocusRequester() }
    var focusedOnce by rememberSaveable { mutableStateOf(false) }

    val filtered = remember(channels.data, search) {
        val q = search.trim().lowercase()
        val list = channels.data.orEmpty()
        if (q.isEmpty()) list else list.filter { it.name.lowercase().contains(q) }
    }

    val listState = rememberLazyListState()
    val indexById = remember(filtered) { filtered.withIndex().associate { (i, c) -> c.id to i } }
    LaunchedEffect(listState, filtered) {
        snapshotFlow {
            // Channel rows are keyed by channel id; other rows (status messages) have string keys.
            val visible = listState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? Int }
            val last = visible.lastOrNull()?.let { indexById[it] } ?: return@snapshotFlow visible
            visible + filtered.subList(last + 1, minOf(filtered.size, last + 1 + PREFETCH_ROWS)).map { it.id }
        }.distinctUntilChanged().collect { vm.nowNext.onVisible(it) }
    }

    val wantsFocus = tv && !focusedOnce && filtered.isNotEmpty()
    LaunchedEffect(wantsFocus) {
        if (wantsFocus && firstRowFocus.requestFocusWhenReady()) focusedOnce = true
    }

    val categoryName =categories.data?.firstOrNull { it.id == categoryId }?.name ?: "All categories"

    Column(Modifier.fillMaxSize()) {
        // .toolbar.sticky
        val toolbarPadding = Modifier.padding(
            start = padding.calculateStartPadding(dir),
            end = padding.calculateEndPadding(dir),
            top = padding.calculateTopPadding(),
            bottom = 8.dp,
        )
        val searchField = @Composable { modifier: Modifier ->
            VTextField(
                value = search,
                onValueChange = { vm.search.value = it },
                placeholder = "Search channels",
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = modifier,
            )
        }
        val categoryButton = @Composable { modifier: Modifier ->
            VButton(onClick = { choosingCategory = true }, modifier = modifier) {
                Text(categoryName, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text("▾", color = VColors.Muted)
            }
        }
        val refreshButton = @Composable {
            IconButtonV(VIcons.Refresh, "Refresh channels", vm::refresh, enabled = !vm.refreshing)
        }
        if (tv) {
            Row(toolbarPadding, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                searchField(Modifier.weight(1f))
                categoryButton(Modifier.widthIn(min = 220.dp, max = 360.dp))
                refreshButton()
            }
        } else {
            Column(toolbarPadding.background(VColors.Bg), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                searchField(Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    categoryButton(Modifier.weight(1f))
                    refreshButton()
                }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = padding.calculateStartPadding(dir),
                end = padding.calculateEndPadding(dir),
                bottom = padding.calculateBottomPadding(),
                top = 4.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            channels.error?.let { item(key = "error") { ErrorText(it) } }
            if (channels.loading && channels.data == null) item(key = "loading") { CenterMessage("Loading channels…") }
            if (channels.data != null && filtered.isEmpty()) item(key = "empty") { CenterMessage("No channels found") }
            itemsIndexed(filtered, key = { _, c -> c.id }) { index, channel ->
                ChannelRow(
                    channel,
                    nowNext[channel.id],
                    now,
                    onClick = { onOpenChannel(channel.id) },
                    modifier = if (index == 0) Modifier.focusRequester(firstRowFocus) else Modifier,
                )
            }
        }
    }

    if (choosingCategory) {
        val options = listOf("" to "All categories") + categories.data.orEmpty().map { it.id to it.name }
        SelectDialog(
            title = "Category",
            options = options,
            selected = options.firstOrNull { it.first == categoryId } ?: options.first(),
            label = { it.second },
            onSelect = { vm.category.value = it.first },
            onDismiss = { choosingCategory = false },
        )
    }
}

@Composable
private fun ChannelRow(channel: Channel, nn: NowNext?, now: Instant, onClick: () -> Unit, modifier: Modifier = Modifier) {
    VCard(onClick = onClick, modifier = modifier.fillMaxWidth(), contentPadding = 10.dp) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            ChannelLogo(channel.logo)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(channel.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                nn?.now?.let { p ->
                    Muted("${formatTime(p.start)} ${p.title}", style = VType.Small, maxLines = 1)
                    ProgressBar(progressFraction(p.start, p.end, now), Modifier.padding(top = 2.dp))
                }
            }
        }
    }
}
