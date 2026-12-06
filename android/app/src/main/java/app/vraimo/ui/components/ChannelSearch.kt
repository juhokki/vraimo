package app.vraimo.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.vraimo.data.Channel
import app.vraimo.ui.LocalScreenPadding
import app.vraimo.ui.common.ChannelIndex
import app.vraimo.data.userMessage
import app.vraimo.ui.common.LocalApi
import app.vraimo.ui.common.NowNextLoader
import app.vraimo.ui.theme.VColors
import app.vraimo.ui.theme.VIcons
import app.vraimo.ui.theme.VType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.foundation.layout.size

private const val MAX_RESULTS = 30

/**
 * The search page, reachable from every page through the Search tab (spec section 2). Choosing a
 * result opens the channel and starts live TV. The keyboard's search key opens the only match, or the
 * search results page ([onShowResults], spec SRCH-07) with several matches, none, or an empty query.
 */
@Composable
fun ChannelSearchScreen(onOpenChannel: (Int) -> Unit, onShowResults: (String) -> Unit) {
    val api = LocalApi.current
    val scope = rememberCoroutineScope()
    val nowNextLoader = remember { NowNextLoader(scope, api) }
    val nowNext by nowNextLoader.data.collectAsState()
    // Not saved: coming back to the page (from a channel or the results) starts with an empty query (SRCH-04).
    var query by remember { mutableStateOf("") }
    var channels by remember { mutableStateOf<List<Channel>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val fieldFocus = remember { FocusRequester() }
    val padding = LocalScreenPadding.current

    LaunchedEffect(api) {
        try {
            channels = ChannelIndex.load(api)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.userMessage()
        }
    }

    val results = remember(channels, query) { ChannelIndex.match(channels.orEmpty(), query, MAX_RESULTS) }

    // Programme on now, only for the visible results.
    val listState = rememberLazyListState()
    LaunchedEffect(listState, results) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? Int } }
            .distinctUntilChanged()
            .collect { nowNextLoader.onVisible(it) }
    }

    Box(Modifier.fillMaxSize().padding(padding).imePadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 720.dp).fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PageTitle("Search")
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = "Search channels",
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    // Picking a result in the list opens it; the search key opens the only match, or the
                    // results page otherwise (several matches, none, or an empty query).
                    onSubmit = {
                        if (results.size == 1) onOpenChannel(results.first().id) else onShowResults(query.trim())
                    },
                    focusRequester = fieldFocus,
                    modifier = Modifier.weight(1f),
                )
                // Opens the search results page, always available, even with no query or no matches (spec SRCH-07).
                IconButtonV(VIcons.Forward, "Show all results", { onShowResults(query.trim()) }, style = BtnStyle.Ghost, tint = VColors.Primary)
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                when {
                    query.isBlank() -> Unit
                    error != null -> ErrorText(error.orEmpty())
                    channels == null -> CenterMessage("Loading channels…")
                    results.isEmpty() -> CenterMessage("No channels found")
                    else -> LazyColumn(
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(results, key = { it.id }) { c ->
                            VCard(Modifier.fillMaxWidth(), onClick = { onOpenChannel(c.id) }, contentPadding = 10.dp) {
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    ChannelLogo(c.logo)
                                    Column(Modifier.weight(1f)) {
                                        Text(c.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        nowNext[c.id]?.now?.let { Muted(it.title, style = VType.Small, maxLines = 1) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    AutoFocus(fieldFocus)
}
