package app.vraimo.ui.tv

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.tv.material3.LocalContentColor as TvLocalContentColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.tv.material3.DrawerValue
import androidx.tv.material3.NavigationDrawer
import androidx.tv.material3.NavigationDrawerItem
import androidx.tv.material3.NavigationDrawerItemDefaults
import app.vraimo.R
import app.vraimo.ui.LocalChromeHidden
import app.vraimo.ui.ChannelRoute
import app.vraimo.ui.LocalScreenPadding
import app.vraimo.ui.components.ChannelSearchOverlay
import app.vraimo.ui.theme.VIcons
import app.vraimo.ui.ShellBanners
import app.vraimo.ui.common.PollLiveStatus
import app.vraimo.ui.common.liveStatusStore
import app.vraimo.ui.components.ToastHost
import app.vraimo.ui.Tab
import app.vraimo.ui.VraimoNavHost
import app.vraimo.ui.currentTab
import app.vraimo.ui.openTab
import app.vraimo.ui.theme.VColors
import app.vraimo.ui.theme.VShapes
import app.vraimo.ui.theme.VType

/** TV shell: side navigation drawer with the Vraimo brand, like the web desktop nav. */
@Composable
fun TvShell() {
    val nav = rememberNavController()
    val chromeHidden = remember { mutableStateOf(false) }
    val entry by nav.currentBackStackEntryAsState()
    val current = entry?.destination.currentTab()
    PollLiveStatus(liveStatusStore())
    var searchOpen by remember { mutableStateOf(false) }
    // Keeps screen state when full-screen video moves the host out of the drawer.
    val host = remember { movableContentOf { VraimoNavHost(nav, Modifier.fillMaxSize()) } }

    CompositionLocalProvider(
        LocalChromeHidden provides chromeHidden,
        // Overscan-safe margins for TV.
        LocalScreenPadding provides PaddingValues(start = 24.dp, end = 48.dp, top = 27.dp, bottom = 27.dp),
    ) {
        Box(Modifier.fillMaxSize().background(VColors.Bg)) {
            if (chromeHidden.value) {
                host()
            } else {
                NavigationDrawer(
                    drawerContent = { value ->
                        Column(
                            Modifier
                                .fillMaxHeight()
                                .background(VColors.Surface)
                                .padding(horizontal = 12.dp, vertical = 27.dp)
                                .selectableGroup(),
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
                                Text("Vraimo", style = VType.SectionTitle)
                            }
                            Tab.entries.forEach { tab ->
                                if (tab == Tab.Settings) {
                                    // Search opens over the current page (spec section 2), after the main tabs like on mobile.
                                    NavigationDrawerItem(
                                        selected = false,
                                        onClick = { searchOpen = true },
                                        leadingContent = { Icon(VIcons.Search, null, Modifier.size(24.dp), tint = TvLocalContentColor.current) },
                                        colors = NavigationDrawerItemDefaults.colors(
                                            containerColor = VColors.Surface,
                                            contentColor = VColors.Text,
                                            inactiveContentColor = VColors.Text,
                                            focusedContainerColor = VColors.Surface2,
                                            focusedContentColor = VColors.Text,
                                        ),
                                        shape = NavigationDrawerItemDefaults.shape(VShapes.Radius),
                                    ) {
                                        Text("Search", color = TvLocalContentColor.current)
                                    }
                                    Spacer(Modifier.weight(1f))
                                }
                                val selected = tab == current
                                NavigationDrawerItem(
                                    selected = selected,
                                    onClick = { nav.openTab(tab) },
                                    // Keep Up/Down inside the drawer at its first and last items.
                                    modifier = Modifier.focusProperties {
                                        if (tab == Tab.entries.first()) up = FocusRequester.Cancel
                                        if (tab == Tab.entries.last()) down = FocusRequester.Cancel
                                    },
                                    leadingContent = {
                                        // Collapsed, the drawer uses one colour for all items; mark the current tab.
                                        // Otherwise follow the item's text colour (tv-material's content colour, not M3's).
                                        val tint = if (selected && value == DrawerValue.Closed) VColors.Primary else TvLocalContentColor.current
                                        Icon(tab.icon, null, Modifier.size(24.dp), tint = tint)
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
                                    Text(tab.label, color = TvLocalContentColor.current)
                                }
                            }
                        }
                    },
                ) {
                    Column(Modifier.fillMaxSize()) {
                        ShellBanners(nav, entry)
                        Box(Modifier.weight(1f)) { host() }
                    }
                }
            }
            ToastHost(Modifier.align(Alignment.BottomCenter).padding(bottom = 27.dp))
        }
    }
    if (searchOpen) {
        ChannelSearchOverlay(
            onOpenChannel = {
                searchOpen = false
                nav.navigate(ChannelRoute(it, autoplay = true))
            },
            onClose = { searchOpen = false },
        )
    }
}
