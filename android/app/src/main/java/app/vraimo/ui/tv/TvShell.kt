package app.vraimo.ui.tv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.tv.material3.LocalContentColor as TvLocalContentColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.tv.material3.DrawerValue
import androidx.tv.material3.ModalNavigationDrawer
import androidx.tv.material3.NavigationDrawerItem
import androidx.tv.material3.NavigationDrawerItemDefaults
import app.vraimo.R
import app.vraimo.ui.ChromeHidden
import app.vraimo.ui.LocalChannelsReset
import app.vraimo.ui.LocalChromeHidden
import app.vraimo.ui.LocalScreenPadding
import app.vraimo.ui.ShellBanners
import app.vraimo.ui.common.PollLiveStatus
import app.vraimo.ui.common.liveStatusStore
import app.vraimo.ui.components.BadgedNavIcon
import app.vraimo.ui.components.SchedulesBadge
import app.vraimo.ui.components.ToastHost
import app.vraimo.ui.Tab
import app.vraimo.ui.VraimoNavHost
import app.vraimo.ui.currentTab
import app.vraimo.ui.openTab
import app.vraimo.ui.theme.VColors
import app.vraimo.ui.theme.VShapes

/** The closed drawer: its icons (tv-material's 56 dp items) with the drawer's own 12 dp padding on each side. */
private val CLOSED_DRAWER_WIDTH = 80.dp

/** TV shell: side navigation drawer with the Vraimo brand, like the web desktop nav. */
@Composable
fun TvShell() {
    val nav = rememberNavController()
    val chromeHidden = remember { ChromeHidden() }
    val channelsReset = remember { mutableIntStateOf(0) }
    val entry by nav.currentBackStackEntryAsState()
    val current = entry?.destination.currentTab()
    val store = liveStatusStore()
    PollLiveStatus(store)
    val status by store.status.collectAsStateWithLifecycle()
    // Keeps screen state when full-screen video moves the host out of the drawer.
    val host = remember { movableContentOf { VraimoNavHost(nav, Modifier.fillMaxSize()) } }
    // APP-01: picking a page in the drawer moves focus into it, which closes the drawer. The page area holds focus
    // (invisibly) at once, and once the old page has gone, focus moves to the new page's first item; a page with
    // nothing to focus yet keeps the hold until something appears.
    val pageFocus = remember { FocusRequester() }
    val holdFocus = remember { FocusRequester() }
    var itemFocused by remember { mutableStateOf(false) }
    var holding by remember { mutableStateOf(false) }
    var holdFocused by remember { mutableStateOf(false) }
    var focusPage by remember { mutableStateOf<Pair<Tab, Int>?>(null) }
    val keyboard = LocalSoftwareKeyboardController.current
    // APP-01: focus entering the drawer goes to the current page's item, not the one nearest on screen.
    val tabFocus = remember { Tab.entries.associateWith { FocusRequester() } }
    var drawerFocused by remember { mutableStateOf(false) }
    // APP-01: Back that nothing in the page uses opens the drawer rather than leaving the app; Back in the drawer
    // leaves. Composed before the pages, so their own Back handling and the navigation's come first.
    val openDrawer = { current?.let { runCatching { tabFocus.getValue(it).requestFocus() } }; Unit }
    BackHandler(enabled = !chromeHidden.value && !drawerFocused, onBack = openDrawer)
    // On the other main pages Back opens the drawer too, rather than going back to the page before (Channels has
    // its own steps, so it uses the handler above, after those). The last Back callback added comes first, so
    // this one is added again on every page change, after the navigation's own.
    // Back in the drawer on another main page goes back to Channels: keep the drawer on the page now shown.
    LaunchedEffect(current) {
        if (drawerFocused) current?.let { runCatching { tabFocus.getValue(it).requestFocus() } }
    }
    val mainPage = entry?.destination?.let { d -> Tab.entries.any { d.hasRoute(it.route::class) } } == true
    val otherMainPage = mainPage && current != Tab.Channels
    LaunchedEffect(focusPage) {
        val tab = focusPage?.first ?: return@LaunchedEffect
        holding = true
        withFrameNanos { }
        runCatching { holdFocus.requestFocus() }
        // Wait for the new page to be fully in (the old one is gone once the new entry is resumed).
        var frames = 0
        while (frames++ < 120) {
            val e = nav.currentBackStackEntry
            if (e?.destination.currentTab() == tab && e?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true) break
            withFrameNanos { }
        }
        // Then its first item, as soon as it has one, unless the page took focus itself or the user moved on.
        repeat(180) {
            if (itemFocused || !holdFocused) return@LaunchedEffect
            runCatching { pageFocus.requestFocus() }
            withFrameNanos { }
            if (itemFocused) {
                // A text field first (Settings): focus it without popping up the keyboard; OK opens it.
                repeat(10) {
                    keyboard?.hide()
                    withFrameNanos { }
                }
                return@LaunchedEffect
            }
        }
    }

    CompositionLocalProvider(
        LocalChromeHidden provides chromeHidden,
        LocalChannelsReset provides channelsReset,
        // Overscan-safe margins for TV.
        LocalScreenPadding provides PaddingValues(start = 24.dp, end = 48.dp, top = 27.dp, bottom = 27.dp),
    ) {
        Box(Modifier.fillMaxSize().background(VColors.Bg)) {
            if (chromeHidden.value) {
                host()
            } else {
                // Opens over the page, so the page isn't laid out again on every frame of the animation (APP-01).
                ModalNavigationDrawer(
                    drawerContent = { value ->
                        Column(
                            Modifier
                                .fillMaxHeight()
                                .background(VColors.Surface)
                                .padding(horizontal = 12.dp, vertical = 27.dp)
                                .selectableGroup()
                                .focusProperties {
                                    onEnter = { current?.let { tabFocus.getValue(it).requestFocus() } }
                                }
                                .focusGroup()
                                .onFocusChanged { drawerFocused = it.hasFocus },
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            // Brand laid out as a drawer item (so the logo lines up with the tab icons) that cannot take focus.
                            NavigationDrawerItem(
                                selected = false,
                                onClick = {},
                                leadingContent = { Image(painterResource(R.drawable.ic_logo), null, Modifier.size(24.dp)) },
                                colors = NavigationDrawerItemDefaults.colors(
                                    containerColor = VColors.Surface,
                                    contentColor = VColors.Text,
                                    inactiveContentColor = VColors.Text,
                                ),
                                modifier = Modifier
                                    .padding(bottom = 16.dp)
                                    .focusProperties { canFocus = false },
                            ) {
                                // Outlined wordmark (web/public/wordmark.svg), so it matches the web and the docs.
                                Image(painterResource(R.drawable.wordmark), "Vraimo", Modifier.height(20.dp))
                            }
                            Tab.entries.forEach { tab ->
                                // Settings sits at the bottom of the drawer, apart from the main pages.
                                if (tab == Tab.Settings) {
                                    Spacer(Modifier.weight(1f))
                                }
                                val selected = tab == current
                                val badge = if (tab == Tab.Schedules) status?.activeSchedules ?: 0 else 0
                                NavigationDrawerItem(
                                    selected = selected,
                                    onClick = {
                                        // Channels always opens on its category list (spec CH-06).
                                        if (tab == Tab.Channels) channelsReset.intValue++
                                        nav.openTab(tab)
                                        focusPage = tab to (focusPage?.second ?: 0) + 1
                                    },
                                    // Keep Up/Down inside the drawer at its first and last items.
                                    modifier = Modifier.focusRequester(tabFocus.getValue(tab)).focusProperties {
                                        if (tab == Tab.entries.first()) up = FocusRequester.Cancel
                                        if (tab == Tab.entries.last()) down = FocusRequester.Cancel
                                    },
                                    leadingContent = {
                                        // Collapsed, the drawer uses one colour for all items; mark the current tab.
                                        // Otherwise follow the item's text colour (tv-material's content colour, not M3's).
                                        val tint = if (selected && value == DrawerValue.Closed) VColors.Primary else TvLocalContentColor.current
                                        // The number is on the icon while the label is hidden (APP-11).
                                        BadgedNavIcon(tab.icon, tint, if (value == DrawerValue.Closed) badge else 0)
                                    },
                                    colors = NavigationDrawerItemDefaults.colors(
                                        containerColor = VColors.Surface,
                                        contentColor = VColors.Text,
                                        inactiveContentColor = VColors.Text,
                                        focusedContainerColor = VColors.Surface2,
                                        focusedContentColor = VColors.Text,
                                        selectedContainerColor = VColors.Surface,
                                        selectedContentColor = VColors.Primary,
                                        focusedSelectedContainerColor = VColors.Primary,
                                        focusedSelectedContentColor = VColors.PrimaryText,
                                    ),
                                    shape = NavigationDrawerItemDefaults.shape(VShapes.Radius),
                                ) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text(tab.label, color = TvLocalContentColor.current)
                                        SchedulesBadge(badge)
                                    }
                                }
                            }
                        }
                    },
                ) {
                    Column(Modifier.fillMaxSize().padding(start = CLOSED_DRAWER_WIDTH)) {
                        ShellBanners(nav, entry)
                        Box(
                            Modifier
                                .weight(1f)
                                .focusRequester(holdFocus)
                                .onFocusChanged { f ->
                                    // Once it lets go, it is no longer a place focus can go.
                                    if (holdFocused && !f.isFocused) holding = false
                                    holdFocused = f.isFocused
                                }
                                .focusable(holding),
                        ) {
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .focusRequester(pageFocus)
                                    .onFocusChanged { itemFocused = it.hasFocus }
                                    .focusGroup(),
                            ) { host() }
                        }
                    }
                }
            }
            ToastHost(Modifier.align(Alignment.BottomCenter).padding(bottom = 27.dp))
            key(entry?.id) {
                BackHandler(enabled = otherMainPage && !chromeHidden.value && !drawerFocused, onBack = openDrawer)
            }
        }
    }
}
