package app.vraimo.ui.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import app.vraimo.ui.ChromeHidden
import app.vraimo.ui.LocalChromeHidden
import androidx.compose.ui.graphics.vector.ImageVector
import app.vraimo.ui.LocalScreenPadding
import app.vraimo.ui.ShellBanners
import app.vraimo.ui.common.PollLiveStatus
import app.vraimo.ui.common.liveStatusStore
import app.vraimo.ui.components.BadgedNavIcon
import app.vraimo.ui.components.ToastHost
import app.vraimo.ui.Tab
import app.vraimo.ui.VraimoNavHost
import app.vraimo.ui.currentTab
import app.vraimo.ui.openTab
import app.vraimo.ui.theme.VColors

/** Phone/tablet shell: content + bottom tab bar (.nav on mobile widths). */
@Composable
fun MobileShell() {
    val nav = rememberNavController()
    val chromeHidden = remember { ChromeHidden() }
    val entry by nav.currentBackStackEntryAsState()
    val current = entry?.destination.currentTab()
    val store = liveStatusStore()
    PollLiveStatus(store)
    val status by store.status.collectAsStateWithLifecycle()

    CompositionLocalProvider(
        LocalChromeHidden provides chromeHidden,
        LocalScreenPadding provides PaddingValues(12.dp),
    ) {
        Column(Modifier.fillMaxSize().background(VColors.Bg)) {
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .then(if (chromeHidden.value) Modifier else Modifier.statusBarsPadding()),
                contentAlignment = Alignment.TopCenter,
            ) {
                Column(Modifier.fillMaxSize()) {
                    if (!chromeHidden.value) ShellBanners(nav, entry)
                    VraimoNavHost(nav, Modifier.weight(1f).fillMaxWidth().widthIn(max = 1200.dp).align(Alignment.CenterHorizontally))
                }
                ToastHost(Modifier.align(Alignment.BottomCenter))
            }
            if (!chromeHidden.value) {
                Column(Modifier.background(VColors.Surface).navigationBarsPadding()) {
                    Box(Modifier.fillMaxWidth().height(1.dp).background(VColors.Border))
                    Row(Modifier.fillMaxWidth().height(60.dp)) {
                        Tab.entries.forEach { tab ->
                            NavItem(tab.label, tab.icon, selected = tab == current, badge = if (tab == Tab.Schedules) status?.activeSchedules ?: 0 else 0) { nav.openTab(tab) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.NavItem(label: String, icon: ImageVector, selected: Boolean, badge: Int, role: Role = Role.Tab, onClick: () -> Unit) {
    val color = if (selected) VColors.Primary else VColors.Muted
    Column(
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .clickable(remember { MutableInteractionSource() }, ripple(bounded = false), role = role, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        BadgedNavIcon(icon, color, badge)
        Text(label, color = color, fontSize = 12.sp)
    }
}
