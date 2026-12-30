package app.vraimo.ui.screens

import app.vraimo.ui.common.GuidePreviewModel
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.focusable
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vraimo.data.Category
import app.vraimo.data.Channel
import app.vraimo.data.ChannelRef
import app.vraimo.data.EpgProgramme
import app.vraimo.data.ScheduleDefaults
import app.vraimo.data.programmeDefaults
import app.vraimo.ui.LocalChannelsReset
import app.vraimo.ui.LocalScreenPadding
import app.vraimo.ui.common.CategorySection
import app.vraimo.ui.common.ChannelsViewModel
import app.vraimo.ui.common.liveStatusStore
import app.vraimo.ui.common.vraimoViewModel
import app.vraimo.ui.components.BtnStyle
import app.vraimo.ui.components.CenterMessage
import app.vraimo.ui.components.ErrorText
import app.vraimo.ui.components.IconButtonV
import app.vraimo.ui.components.Muted
import app.vraimo.ui.components.PageTitle
import app.vraimo.ui.components.TapSize
import app.vraimo.ui.components.ProgrammeDialog
import app.vraimo.ui.components.focusRing
import app.vraimo.ui.components.leftExits
import app.vraimo.ui.components.requestFocusWhenReady
import app.vraimo.ui.tv.HoldBack
import app.vraimo.ui.theme.LocalIsTv
import app.vraimo.ui.theme.VColors
import app.vraimo.ui.theme.VIcons
import app.vraimo.ui.theme.VShapes
import app.vraimo.ui.theme.VType

/** Width from which categories and guide sit side by side (web: 1024 CSS px). */
private val WIDE_MIN = 840.dp

/** Rows of the category list: section titles, the empty-favorites hint and categories. */
private sealed interface CatEntry {
    val key: String

    data class Header(val section: CategorySection) : CatEntry {
        override val key = "header-$section"
    }

    data object Hint : CatEntry {
        override val key = "hint"
    }

    data class Item(val section: CategorySection, val category: Category) : CatEntry {
        override val key = "$section-${category.id}"
    }
}

/** Port of Channels.tsx (spec section 3). */
@Composable
fun ChannelsScreen(onOpenChannel: (Int) -> Unit) {
    val vm = vraimoViewModel { container, api -> ChannelsViewModel(container, api) }
    // The preview hands its player to the channel screen when it plays that channel; otherwise it stops and
    // parks its viewer, so the channel screen takes the stream over (CH-21).
    val openChannel = { id: Int ->
        vm.preview.open(id)
        onOpenChannel(id)
    }
    // TV: holding Back opens the channel the preview plays (CH-20), which plays on full screen (CH-21).
    HoldBack(vm.preview.playing) { vm.preview.selection?.let { openChannel(it.channel.id) } }
    val categories by vm.categories.state.collectAsStateWithLifecycle()
    val favoritesState by vm.favorites.state.collectAsStateWithLifecycle()
    val channels by vm.channels.state.collectAsStateWithLifecycle()
    val categoryId by vm.category.collectAsStateWithLifecycle()
    val epg by vm.epg.data.collectAsStateWithLifecycle()
    val epgLoading by vm.epg.loading.collectAsStateWithLifecycle()
    val epgFailure by vm.epg.failure.collectAsStateWithLifecycle()
    val status by liveStatusStore().status.collectAsStateWithLifecycle()
    val tv = LocalIsTv.current
    val padding = LocalScreenPadding.current
    val dir = LocalLayoutDirection.current

    var selected by remember { mutableStateOf<Pair<Channel, EpgProgramme>?>(null) }
    var record by remember { mutableStateOf<Pair<Channel, ScheduleDefaults>?>(null) }

    val favIds = vm.favIds
    // Favorites are settled once the server answered (or failed, then there are none to show).
    val favoritesSettled = favIds != null || favoritesState.error != null
    val favoriteList = remember(categories.data, favIds) { categories.data.orEmpty().filter { favIds?.contains(it.id) == true } }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // TV works like small screens (list, then guide), so the guide gets the whole width.
        val wide = !tv && maxWidth >= WIDE_MIN

        val reset = LocalChannelsReset.current.value
        // CH-07: large screens always show a category: the first favorite, else the first category.
        // APP-01: TV starts with that category selected in the list (focused) and its guide beside it, not opened.
        val autoOpen = wide || (tv && !vm.autoOpened && reset == 0 && vm.lastCategory == null)
        LaunchedEffect(autoOpen, categoryId, favoritesSettled, categories.data) {
            if (!autoOpen || categoryId != null || !favoritesSettled) return@LaunchedEffect
            val first = favoriteList.firstOrNull()
            val pick = when {
                first != null -> first.id to CategorySection.Favorites
                categories.data?.isNotEmpty() == true -> categories.data!!.first().id to CategorySection.All
                else -> return@LaunchedEffect
            }
            if (wide) vm.select(pick.first, pick.second) else {
                vm.showBeside(pick.first, pick.second)
                vm.autoOpened = true
            }
        }
        // TV: picking Channels in the drawer always shows the category list, even when a guide was open.
        LaunchedEffect(reset) {
            if (reset != vm.handledReset) {
                vm.handledReset = reset
                if (!wide) vm.clearSelection()
            }
        }
        // CH-06: on small screens the guide is a step after the list; Back returns to the list.
        BackHandler(enabled = !wide && categoryId != null) { vm.clearSelection() }

        val categoryPanel = @Composable { modifier: Modifier ->
            CategoryPanel(
                vm = vm,
                categories = categories.data,
                loading = categories.loading,
                error = categories.error,
                favoriteList = favoriteList,
                // TV: returning to the list scrolls to and focuses the category just closed.
                selectedId = categoryId ?: if (tv) vm.lastCategory else null,
                scrollToSelected = wide || tv,
                // Only while the list is what's shown: opening a category moves focus to the guide instead.
                takeFocus = categoryId == null,
                modifier = modifier,
            )
        }
        val guidePanel = @Composable { modifier: Modifier ->
            // Small screens and TV: while the list shows, the guide beside it keeps the category last opened (CH-06).
            val id = categoryId ?: if (wide) null else vm.lastCategory
            val name = categories.data?.firstOrNull { it.id == id }?.name
            // TV: the category list is gone, so move focus into the guide once per opened category: to the
            // selection when this guide has it, otherwise to the first channel (CH-06).
            val entry = remember { GuideEntryFocus() }
            // Keyed on the opened category: the guide beside the list (categoryId null) never takes focus.
            var focusedFirst by rememberSaveable(id) { mutableStateOf(false) }
            // The first row's cell on now exists once its guide data is in, or failed to load (channel names can't take focus). While
            // another category's channels load, the previous list stays: wait for this category's.
            val hasRows = channels.data?.firstOrNull()?.let { it.categoryId == id && (it.id in epg || epgFailure?.channels?.contains(it.id) == true) } == true
            // Until that cell exists, an invisible holder in the guide keeps focus, so it never falls back to the
            // navigation drawer when the list slides away (CH-06).
            val holder = remember { FocusRequester() }
            var holding by remember { mutableStateOf(false) }
            var holderFocused by remember { mutableStateOf(false) }
            var leftHolder by remember { mutableStateOf(false) }
            LaunchedEffect(categoryId) {
                if (categoryId == null) focusedFirst = false
                leftHolder = false
            }
            LaunchedEffect(tv, categoryId, hasRows) {
                if (!tv || categoryId == null || focusedFirst) return@LaunchedEffect
                if (hasRows) {
                    // Moved on while waiting (e.g. to the back button): leave focus where it is.
                    focusedFirst = if (leftHolder) true else entry.request()
                    holding = false
                } else {
                    holding = true
                    holder.requestFocusWhenReady()
                }
            }
            // TV: Left past the guide's left edge returns to the category list, like Back (CH-06).
            Column(modifier.leftExits(tv && !wide) { vm.clearSelection() }) {
                Box(
                    Modifier
                        .size(1.dp)
                        .focusRequester(holder)
                        .onFocusChanged { f ->
                            if (holderFocused && !f.isFocused) {
                                holding = false
                                leftHolder = true
                            }
                            holderFocused = f.isFocused
                        }
                        .focusable(holding),
                )
                Row(
                    // Same height as the category list header, so both titles share a line on large screens.
                    Modifier.fillMaxWidth().padding(bottom = 4.dp).heightIn(min = TapSize),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!wide) IconButtonV(VIcons.Back, "Back to categories", { vm.clearSelection() }, style = BtnStyle.Ghost, tint = VColors.Primary)
                    if (name != null && id != null) {
                        PageTitle(name, Modifier.weight(1f))
                        val isFavorite = favIds?.contains(id) == true
                        IconButtonV(
                            if (isFavorite) VIcons.StarFilled else VIcons.Star,
                            if (isFavorite) "Remove from favorites" else "Add to favorites",
                            { vm.toggleFavorite(id) },
                            style = BtnStyle.Ghost,
                            // .star-btn: muted outline, purple when a favorite.
                            tint = if (isFavorite) VColors.Primary else VColors.Muted,
                        )
                    }
                }
                vm.favError?.let { ErrorText(it, Modifier.padding(bottom = 8.dp)) }
                if (id != null) GuidePreview(vm.preview, onOpen = { vm.preview.selection?.let { openChannel(it.channel.id) } })
                val list = channels.data
                when {
                    channels.error != null -> ErrorText(channels.error.orEmpty())
                    list == null && id != null -> CenterMessage("Loading channels…")
                    list?.isEmpty() == true -> CenterMessage("No channels in this category")
                    list != null -> EpgGrid(
                        channels = list,
                        epg = epg,
                        epgLoading = epgLoading,
                        epgFailure = epgFailure,
                        channelsLoading = channels.loading,
                        onLoadGuide = vm.epg::load,
                        isSelected = vm.preview::isSelected,
                        selectedChannel = vm.preview.selection?.channel?.id,
                        onChoose = { c, p -> if (vm.preview.choose(c, p)) openChannel(c.id) },
                        onOpen = { c -> openChannel(c.id) },
                        onSelectProgramme = { c, p -> selected = c to p },
                        entryFocus = entry,
                        onBrowse = if (tv) ({ c, p -> vm.preview.browsing = GuidePreviewModel.Selection(c, p) }) else null,
                        onBrowseEnd = { vm.preview.browsing = null },
                        onLeftEdge = if (tv && !wide) ({ vm.clearSelection() }) else null,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        val content = Modifier.padding(
            start = padding.calculateStartPadding(dir),
            end = padding.calculateEndPadding(dir),
            top = padding.calculateTopPadding(),
        )
        if (wide) {
            Row(content.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                categoryPanel(Modifier.width(280.dp).fillMaxHeight())
                guidePanel(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            // CH-06: the list slides in from the left and pushes the guide right by its width, so the guide stays
            // partly visible (dimmed, not usable); choosing a category slides the list out again.
            val browsing = categoryId == null
            val listWidth = if (tv) 300.dp else minOf(maxWidth * 0.8f, 320.dp)
            val slide by animateDpAsState(if (browsing) listWidth else 0.dp, tween(250), label = "categories")
            Box(content.fillMaxSize().clipToBounds()) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .offset { IntOffset(slide.roundToPx(), 0) }
                        .alpha(if (browsing) 0.4f else 1f)
                        .then(if (browsing) Modifier.focusProperties { onEnter = { cancelFocusChange() } }.focusGroup() else Modifier),
                ) {
                    // Nothing beside the list before any category has been opened.
                    if (categoryId != null || vm.lastCategory != null) guidePanel(Modifier.fillMaxSize())
                    // Tapping the dimmed guide returns to it.
                    if (browsing) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .pointerInput(Unit) {
                                    detectTapGestures { vm.lastCategory?.let { vm.select(it, vm.section) } }
                                },
                        )
                    }
                }
                // Composed while shown or sliding, so it can't take focus once it has slid out.
                if (browsing || slide > 0.dp) {
                    categoryPanel(
                        Modifier
                            .width(listWidth)
                            .fillMaxHeight()
                            .offset { IntOffset((slide - listWidth).roundToPx(), 0) }
                            .background(VColors.Bg)
                            .padding(end = 12.dp),
                    )
                }
            }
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

@Composable
private fun CategoryPanel(
    vm: ChannelsViewModel,
    categories: List<Category>?,
    loading: Boolean,
    error: String?,
    favoriteList: List<Category>,
    selectedId: String?,
    /** Large screens: keep the selected entry in view, in the section it was picked from (CH-08). */
    scrollToSelected: Boolean,
    /** TV: focus the selected category (returning to the list). */
    takeFocus: Boolean,
    modifier: Modifier = Modifier,
) {
    val tv = LocalIsTv.current
    val favIds = vm.favIds
    val entries = remember(categories, favoriteList, favIds, vm.favoritesOpen, vm.allOpen) {
        buildList {
            add(CatEntry.Header(CategorySection.Favorites))
            if (vm.favoritesOpen) {
                if (favoriteList.isEmpty()) add(CatEntry.Hint) else favoriteList.forEach { add(CatEntry.Item(CategorySection.Favorites, it)) }
            }
            add(CatEntry.Header(CategorySection.All))
            if (vm.allOpen) categories.orEmpty().forEach { add(CatEntry.Item(CategorySection.All, it)) }
        }
    }
    // The entry to keep in view: in the section it was picked from, else wherever it appears.
    val selectedIndex = entries.indexOfFirst { it is CatEntry.Item && it.category.id == selectedId && it.section == vm.section }
        .takeIf { it >= 0 } ?: entries.indexOfFirst { it is CatEntry.Item && it.category.id == selectedId }
    val listState = rememberLazyListState()
    val selectedFocus = remember { FocusRequester() }
    // Picking Channels in the TV drawer focuses the selected category again (APP-01, CH-06).
    val reset = LocalChannelsReset.current.value
    // (Saved state comes back with the page, so it records which pick it focused for rather than just "focused".)
    var focusedFor by rememberSaveable { mutableStateOf<Int?>(null) }

    LaunchedEffect(scrollToSelected, selectedIndex, categories != null) {
        if (scrollToSelected && selectedIndex >= 0) listState.scrollIntoView(selectedIndex)
    }
    // TV: start on the selected category rather than in the navigation drawer.
    LaunchedEffect(tv, selectedIndex, takeFocus, reset) {
        if (tv && takeFocus && focusedFor != reset && selectedIndex >= 0 && selectedFocus.requestFocusWhenReady()) focusedFor = reset
    }

    Column(modifier) {
        // As tall as the guide header (whose star button sets its height), so the titles line up side by side.
        Box(Modifier.padding(bottom = 4.dp).heightIn(min = TapSize), contentAlignment = Alignment.CenterStart) {
            PageTitle("Categories")
        }
        when {
            error != null && categories == null -> ErrorText(error)
            loading && categories == null -> CenterMessage("Loading categories…")
        }
        if (categories != null) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = LocalScreenPadding.current.calculateBottomPadding()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(entries, key = { it.key }) { entry ->
                    when (entry) {
                        is CatEntry.Header -> SectionToggle(
                            title = if (entry.section == CategorySection.Favorites) "Favorites" else "All categories",
                            open = if (entry.section == CategorySection.Favorites) vm.favoritesOpen else vm.allOpen,
                            onToggle = { vm.toggleSection(entry.section) },
                        )
                        CatEntry.Hint -> Muted(
                            "Tap ☆ on a category to add it here",
                            style = VType.Small,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                        is CatEntry.Item -> {
                            val isSelected = entry.category.id == selectedId
                            CategoryItem(
                                name = entry.category.name,
                                selected = isSelected,
                                // The star marks favorites inside "All categories"; redundant under Favorites.
                                starred = entry.section == CategorySection.All && favIds?.contains(entry.category.id) == true,
                                onClick = { vm.select(entry.category.id, entry.section) },
                                modifier = if (entries.indexOf(entry) == selectedIndex) Modifier.focusRequester(selectedFocus) else Modifier,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Scrolls only when the item isn't fully visible, centring it. */
private suspend fun LazyListState.scrollIntoView(index: Int) {
    val info = layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.index == index }
    val fullyVisible = item != null && item.offset >= info.viewportStartOffset && item.offset + item.size <= info.viewportEndOffset
    if (!fullyVisible) {
        val viewport = info.viewportEndOffset - info.viewportStartOffset
        scrollToItem(index, -(viewport / 3))
    }
}

@Composable
private fun SectionToggle(title: String, open: Boolean, onToggle: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Row(
        Modifier
            .fillMaxWidth()
            .focusRing(focused, VShapes.Radius, grow = false)
            .clip(VShapes.Radius)
            .clickable(interaction, ripple(), role = Role.Button, onClick = onToggle)
            .heightIn(min = 40.dp)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            VIcons.Chevron,
            if (open) "Collapse" else "Expand",
            Modifier.size(18.dp).rotate(if (open) 90f else 0f),
            tint = VColors.Muted,
        )
        Text(title, style = VType.Label)
    }
}

@Composable
private fun CategoryItem(name: String, selected: Boolean, starred: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val tv = LocalIsTv.current
    Row(
        modifier
            .fillMaxWidth()
            .focusRing(focused, VShapes.Radius, grow = false)
            .clip(VShapes.Radius)
            .background(if (selected) VColors.Surface2 else VColors.Surface)
            .border(1.dp, if (selected) VColors.Primary else VColors.Border, VShapes.Radius)
            // TV: Right opens the category, like OK (and Left in its guide comes back, CH-06).
            .onPreviewKeyEvent { e ->
                val open = tv && e.type == KeyEventType.KeyDown && e.key == Key.DirectionRight
                if (open) onClick()
                open
            }
            .clickable(interaction, ripple(), role = Role.Button, onClick = onClick)
            .heightIn(min = 44.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (starred) Icon(VIcons.StarFilled, "Favorite", Modifier.size(16.dp), tint = VColors.Primary)
        Icon(VIcons.Chevron, null, Modifier.size(18.dp).alpha(0.6f), tint = VColors.Text)
    }
}
