package app.vraimo.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.vraimo.data.Channel
import app.vraimo.data.ChannelRef
import app.vraimo.data.EpgProgramme
import app.vraimo.data.ScheduleDefaults
import app.vraimo.data.VraimoApi
import app.vraimo.data.programmeDefaults
import app.vraimo.ui.LocalScreenPadding
import app.vraimo.ui.common.ChannelIndex
import app.vraimo.ui.common.EpgLoader
import app.vraimo.ui.common.GuidePreviewModel
import app.vraimo.AppContainer
import app.vraimo.ui.common.Resource
import app.vraimo.ui.common.liveStatusStore
import app.vraimo.ui.common.vraimoViewModel
import app.vraimo.ui.components.BtnStyle
import app.vraimo.ui.components.CenterMessage
import app.vraimo.ui.components.ErrorText
import app.vraimo.ui.components.IconButtonV
import app.vraimo.ui.components.PageTitle
import app.vraimo.ui.components.ProgrammeDialog
import app.vraimo.ui.components.leftExits
import app.vraimo.ui.components.requestFocusWhenReady
import app.vraimo.ui.tv.HoldBack
import app.vraimo.ui.theme.LocalIsTv
import app.vraimo.ui.theme.VColors
import app.vraimo.ui.theme.VIcons

private const val MAX_RESULTS = 50

class SearchResultsViewModel(container: AppContainer, api: VraimoApi, query: String) : ViewModel() {
    val channels = Resource(viewModelScope) { ChannelIndex.match(ChannelIndex.load(api), query, MAX_RESULTS) }
    val epg = EpgLoader(viewModelScope, api)
    /** The guide's selection and preview (SRCH-07, CH-20). */
    val preview = GuidePreviewModel(container, api, viewModelScope)

    override fun onCleared() {
        preview.release()
    }
}

/** Port of SearchResults.tsx: every channel matching a search, with their guide (spec SRCH-07). */
@Composable
fun SearchResultsScreen(query: String, onBack: () -> Unit, onOpenChannel: (Int) -> Unit) {
    val vm = vraimoViewModel(key = "search:$query") { container, api -> SearchResultsViewModel(container, api, query) }
    // The preview hands its player to the channel screen when it plays that channel; otherwise it stops and
    // parks its viewer, so the channel screen takes the stream over (CH-21).
    val openChannel = { id: Int ->
        vm.preview.open(id)
        onOpenChannel(id)
    }
    // TV: holding Back opens the channel the preview plays (CH-20), which plays on full screen (CH-21).
    HoldBack(vm.preview.playing) { vm.preview.selection?.let { openChannel(it.channel.id) } }
    val channels by vm.channels.state.collectAsStateWithLifecycle()
    val epg by vm.epg.data.collectAsStateWithLifecycle()
    val epgLoading by vm.epg.loading.collectAsStateWithLifecycle()
    val epgFailure by vm.epg.failure.collectAsStateWithLifecycle()
    val status by liveStatusStore().status.collectAsStateWithLifecycle()
    val tv = LocalIsTv.current
    val padding = LocalScreenPadding.current
    val dir = LocalLayoutDirection.current

    var selected by remember { mutableStateOf<Pair<Channel, EpgProgramme>?>(null) }
    var record by remember { mutableStateOf<Pair<Channel, ScheduleDefaults>?>(null) }

    // TV: start on the first result, once.
    val firstRow = remember { FocusRequester() }
    var focusedFirst by rememberSaveable { mutableStateOf(false) }
    // The first row's cell on now exists once its guide data is in, or failed to load (channel names can't take focus).
    val hasRows = channels.data?.firstOrNull()?.let { it.id in epg || epgFailure?.channels?.contains(it.id) == true } == true
    LaunchedEffect(tv, hasRows) {
        if (tv && hasRows && !focusedFirst) focusedFirst = firstRow.requestFocusWhenReady()
    }

    Column(
        Modifier
            .fillMaxSize()
            .padding(
                start = padding.calculateStartPadding(dir),
                end = padding.calculateEndPadding(dir),
                top = padding.calculateTopPadding(),
            )
            // TV: Left past the guide's left edge goes back, like on a category's guide.
            .leftExits(tv, onBack),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButtonV(VIcons.Back, "Back", onBack, style = BtnStyle.Ghost, tint = VColors.Primary)
            PageTitle(if (query.isBlank()) "Search results" else "Results for “$query”", Modifier.weight(1f))
        }
        GuidePreview(vm.preview, onOpen = { vm.preview.selection?.let { openChannel(it.channel.id) } })
        val list = channels.data
        when {
            channels.error != null && list == null -> ErrorText(channels.error.orEmpty())
            list == null -> CenterMessage("Loading channels…")
            list.isEmpty() -> CenterMessage("No channels found")
            else -> EpgGrid(
                channels = list,
                epg = epg,
                epgLoading = epgLoading,
                epgFailure = epgFailure,
                channelsLoading = false,
                onLoadGuide = vm.epg::load,
                isSelected = vm.preview::isSelected,
                selectedChannel = vm.preview.selection?.channel?.id,
                onChoose = { c, p -> if (vm.preview.choose(c, p)) openChannel(c.id) },
                onOpen = { c -> openChannel(c.id) },
                onSelectProgramme = { c, p -> selected = c to p },
                firstRowFocus = firstRow,
                onBrowse = if (tv) ({ c, p -> vm.preview.browsing = GuidePreviewModel.Selection(c, p) }) else null,
                onBrowseEnd = { vm.preview.browsing = null },
                onLeftEdge = if (tv) onBack else null,
                modifier = Modifier.weight(1f),
            )
        }
    }

    selected?.let { (channel, p) ->
        ProgrammeDialog(
            channelName = channel.name,
            channelLogo = channel.logo,
            programme = p,
            recordingActive = status?.recordingActive == true,
            onRecord = {
                record = channel to programmeDefaults(p)
                selected = null
            },
            onClose = { selected = null },
        )
    }
    record?.let { (channel, defaults) ->
        ScheduleFormSheet(
            channel = ChannelRef(channel.id, channel.name),
            defaults = defaults,
            onClose = { record = null },
            onSaved = { record = null },
        )
    }
}
