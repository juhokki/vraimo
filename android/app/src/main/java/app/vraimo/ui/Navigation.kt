package app.vraimo.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import app.vraimo.ui.screens.ChannelDetailScreen
import app.vraimo.ui.screens.ChannelsScreen
import app.vraimo.ui.screens.RecordingPlayerScreen
import app.vraimo.ui.screens.RecordingsScreen
import app.vraimo.ui.screens.SchedulesScreen
import app.vraimo.ui.screens.SearchResultsScreen
import app.vraimo.ui.components.ChannelSearchScreen
import app.vraimo.ui.screens.SettingsScreen
import app.vraimo.ui.components.StatusBanners
import app.vraimo.ui.theme.LocalIsTv
import app.vraimo.ui.theme.VIcons
import kotlinx.serialization.Serializable

@Serializable object ChannelsRoute
/** autoplay: start live TV on arrival (from the guide, search or the live banner; spec CHD-03). */
@Serializable data class ChannelRoute(val id: Int, val autoplay: Boolean = false)
/** The search page: a field and the matching channels as you type (spec section 2). */
@Serializable object SearchRoute
/** Every channel matching a search, with their guide (spec SRCH-07). */
@Serializable data class SearchResultsRoute(val query: String)
@Serializable object SchedulesRoute
@Serializable object RecordingsRoute
@Serializable data class RecordingRoute(val id: Int)
@Serializable object SettingsRoute

enum class Tab(val label: String, val icon: ImageVector, val route: Any) {
    Channels("Channels", VIcons.Channels, ChannelsRoute),
    Schedules("Schedules", VIcons.Schedules, SchedulesRoute),
    Recordings("Recordings", VIcons.Recordings, RecordingsRoute),
    Search("Search", VIcons.Search, SearchRoute),
    Settings("Settings", VIcons.Settings, SettingsRoute),
}

fun NavDestination?.currentTab(): Tab? = when {
    this == null -> null
    hasRoute(ChannelsRoute::class) || hasRoute(ChannelRoute::class) -> Tab.Channels
    hasRoute(SchedulesRoute::class) -> Tab.Schedules
    hasRoute(RecordingsRoute::class) || hasRoute(RecordingRoute::class) -> Tab.Recordings
    hasRoute(SearchRoute::class) || hasRoute(SearchResultsRoute::class) -> Tab.Search
    hasRoute(SettingsRoute::class) -> Tab.Settings
    else -> null
}

/** Id of the recording whose player is open, if any. */
fun NavBackStackEntry?.openRecordingId(): Int? =
    this?.takeIf { it.destination.hasRoute(RecordingRoute::class) }?.toRoute<RecordingRoute>()?.id

/** Recording banner and live banner actions, shared by both shells. */
@Composable
fun ShellBanners(nav: NavHostController, entry: NavBackStackEntry?) {
    StatusBanners(
        currentRecordingId = entry.openRecordingId(),
        onWatchRecording = { nav.navigate(RecordingRoute(it)) },
        onJoin = { nav.navigate(ChannelRoute(it, autoplay = true)) },
    )
}

fun NavHostController.openTab(tab: Tab) {
    navigate(tab.route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/** Padding for normal page content; full-screen video ignores it. */
val LocalScreenPadding = compositionLocalOf { PaddingValues() }

/**
 * Whether the shell hides its navigation: true while any screen shows full-screen video. Counted, as going from one
 * player to another (CHD-11) composes the new screen before the old one is disposed.
 */
class ChromeHidden {
    private var screens by mutableIntStateOf(0)
    val value: Boolean get() = screens > 0

    fun add() { screens++ }

    fun remove() { screens-- }
}

val LocalChromeHidden = compositionLocalOf { ChromeHidden() }

/** TV: bumped each time Channels is picked in the drawer, so the page goes back to its category list (spec CH-06). */
val LocalChannelsReset = compositionLocalOf<State<Int>> { mutableIntStateOf(0) }

/** Hides the shell's navigation while the calling screen is shown. */
@Composable
fun HideChrome() {
    val state = LocalChromeHidden.current
    DisposableEffect(state) {
        state.add()
        onDispose { state.remove() }
    }
}

@Composable
fun VraimoNavHost(nav: NavHostController, modifier: Modifier = Modifier) {
    val pages: NavGraphBuilder.() -> Unit = {
        composable<ChannelsRoute> {
            ChannelsScreen(onOpenChannel = { nav.navigate(ChannelRoute(it, autoplay = true)) })
        }
        composable<ChannelRoute> { entry ->
            val route = entry.toRoute<ChannelRoute>()
            ChannelDetailScreen(
                channelId = route.id,
                autoplay = route.autoplay,
                onBack = { nav.popBackStack() },
                onWatchRecording = { nav.navigate(RecordingRoute(it)) },
            )
        }
        composable<SearchRoute> {
            ChannelSearchScreen(
                onOpenChannel = { nav.navigate(ChannelRoute(it, autoplay = true)) },
                onShowResults = { nav.navigate(SearchResultsRoute(it)) },
            )
        }
        composable<SearchResultsRoute> { entry ->
            SearchResultsScreen(
                query = entry.toRoute<SearchResultsRoute>().query,
                onBack = { nav.popBackStack() },
                onOpenChannel = { nav.navigate(ChannelRoute(it, autoplay = true)) },
            )
        }
        composable<SchedulesRoute> { SchedulesScreen() }
        composable<RecordingsRoute> {
            RecordingsScreen(onPlay = { nav.navigate(RecordingRoute(it)) })
        }
        composable<RecordingRoute> { entry ->
            RecordingPlayerScreen(
                recordingId = entry.toRoute<RecordingRoute>().id,
                onBack = { nav.popBackStack() },
            )
        }
        composable<SettingsRoute> { SettingsScreen() }
    }
    if (LocalIsTv.current) {
        // No animation between pages: keys only reach the new page once it has ended, so a press made right after
        // e.g. Back from a player would be lost (spec APP-01).
        NavHost(
            nav,
            startDestination = ChannelsRoute,
            modifier = modifier,
            enterTransition = { EnterTransition.None },
            exitTransition = { ExitTransition.None },
            popEnterTransition = { EnterTransition.None },
            popExitTransition = { ExitTransition.None },
            predictivePopEnterTransition = { EnterTransition.None },
            predictivePopExitTransition = { ExitTransition.None },
            builder = pages,
        )
    } else {
        NavHost(nav, startDestination = ChannelsRoute, modifier = modifier, builder = pages)
    }
}
