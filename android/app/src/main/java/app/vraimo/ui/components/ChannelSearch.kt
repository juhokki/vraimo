package app.vraimo.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.vraimo.data.Channel
import app.vraimo.data.VraimoApi
import app.vraimo.data.userMessage
import app.vraimo.ui.common.LocalApi
import app.vraimo.ui.common.NowNextLoader
import app.vraimo.ui.theme.VColors
import app.vraimo.ui.theme.VIcons
import app.vraimo.ui.theme.VType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.distinctUntilChanged

private const val MAX_RESULTS = 30

/** All channels, loaded the first time search opens and kept for the session (spec SRCH-01). */
private object SearchChannels {
    private var server: String? = null
    private var channels: List<Channel>? = null

    suspend fun load(api: VraimoApi): List<Channel> {
        val key = api.baseUrl.toString()
        channels?.takeIf { server == key }?.let { return it }
        return api.channels().also {
            server = key
            channels = it
        }
    }
}

/**
 * Full-screen channel search, reachable from every page (spec section 2). Back closes it at once;
 * choosing a result opens the channel and starts live TV.
 */
@Composable
fun ChannelSearchOverlay(onOpenChannel: (Int) -> Unit, onClose: () -> Unit) {
    val api = LocalApi.current
    val scope = rememberCoroutineScope()
    val nowNextLoader = remember { NowNextLoader(scope, api) }
    val nowNext by nowNextLoader.data.collectAsState()
    var query by remember { mutableStateOf("") }
    var channels by remember { mutableStateOf<List<Channel>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val fieldFocus = remember { FocusRequester() }

    LaunchedEffect(api) {
        try {
            channels = SearchChannels.load(api)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.userMessage()
        }
    }

    val results = remember(channels, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) emptyList() else channels.orEmpty().filter { it.name.lowercase().contains(q) }.take(MAX_RESULTS)
    }

    // Programme on now, only for the visible results.
    val listState = rememberLazyListState()
    LaunchedEffect(listState, results) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? Int } }
            .distinctUntilChanged()
            .collect { nowNextLoader.onVisible(it) }
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .background(VColors.Bg)
                .systemBarsPadding()
                .imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = "Search channels",
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    focusRequester = fieldFocus,
                    modifier = Modifier.weight(1f),
                )
                IconButtonV(VIcons.Close, "Close search", onClose, style = BtnStyle.Ghost)
            }
            Box(Modifier.widthIn(max = 720.dp).fillMaxWidth().weight(1f)) {
                when {
                    query.isBlank() -> Unit
                    error != null -> ErrorText(error.orEmpty(), Modifier.padding(16.dp))
                    channels == null -> CenterMessage("Loading channels…")
                    results.isEmpty() -> CenterMessage("No channels found")
                    else -> LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 12.dp),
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
