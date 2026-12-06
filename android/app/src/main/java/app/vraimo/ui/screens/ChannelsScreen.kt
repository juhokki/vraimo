package app.vraimo.ui.screens

import androidx.activity.compose.BackHandler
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
    val categories by vm.categories.state.collectAsStateWithLifecycle()
    val favoritesState by vm.favorites.state.collectAsStateWithLifecycle()
    val channels by vm.channels.state.collectAsStateWithLifecycle()
    val categoryId by vm.category.collectAsStateWithLifecycle()
    val epg by vm.epg.data.collectAsStateWithLifecycle()
    val epgLoading by vm.epg.loading.collectAsStateWithLifecycle()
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

        // CH-07: large screens always show a category: the first favorite, else the first category.
        LaunchedEffect(wide, categoryId, favoritesSettled, categories.data) {
            if (!wide || categoryId != null || !favoritesSettled) return@LaunchedEffect
            val first = favoriteList.firstOrNull()
            when {
                first != null -> vm.select(first.id, CategorySection.Favorites)
                categories.data?.isNotEmpty() == true -> vm.select(categories.data!!.first().id, CategorySection.All)
            }
        }
        // TV: picking Channels in the drawer always shows the category list, even when a guide was open.
        val reset = LocalChannelsReset.current.value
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
                modifier = modifier,
            )
        }
        val guidePanel = @Composable { modifier: Modifier ->
            val id = categoryId
            val name = categories.data?.firstOrNull { it.id == id }?.name
            // TV: the category list is gone, so move focus to the first channel once per opened category.
            val firstRow = remember { FocusRequester() }
            var focusedFirst by rememberSaveable(id) { mutableStateOf(false) }
            val hasRows = channels.data?.isNotEmpty() == true
            LaunchedEffect(tv, id, hasRows) {
                if (tv && hasRows && !focusedFirst) focusedFirst = firstRow.requestFocusWhenReady()
            }
            // TV: Left past the guide's left edge returns to the category list, like Back (CH-06).
            Column(modifier.leftExits(tv && !wide) { vm.clearSelection() }) {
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
                val list = channels.data
                when {
                    channels.error != null -> ErrorText(channels.error.orEmpty())
                    list == null && id != null -> CenterMessage("Loading channels…")
                    list?.isEmpty() == true -> CenterMessage("No channels in this category")
                    list != null -> EpgGrid(
                        channels = list,
                        epg = epg,
                        epgLoading = epgLoading,
                        channelsLoading = channels.loading,
                        onLoadGuide = vm.epg::load,
                        onOpenChannel = onOpenChannel,
                        onSelectProgramme = { c, p -> selected = c to p },
                        firstRowFocus = firstRow,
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
        when {
            wide -> Row(content.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                categoryPanel(Modifier.width(if (tv) 300.dp else 280.dp).fillMaxHeight())
                guidePanel(Modifier.weight(1f).fillMaxHeight())
            }
            categoryId == null -> categoryPanel(content.fillMaxSize())
            else -> guidePanel(content.fillMaxSize())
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
    var focusedOnce by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(scrollToSelected, selectedIndex, categories != null) {
        if (scrollToSelected && selectedIndex >= 0) listState.scrollIntoView(selectedIndex)
    }
    // TV: start on the selected category rather than in the navigation drawer.
    LaunchedEffect(tv, selectedIndex) {
        if (tv && !focusedOnce && selectedIndex >= 0 && selectedFocus.requestFocusWhenReady()) focusedOnce = true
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
            .focusRing(focused, VShapes.Radius)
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
            .focusRing(focused, VShapes.Radius)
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
