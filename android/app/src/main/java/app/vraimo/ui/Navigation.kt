package app.vraimo.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import app.vraimo.ui.screens.ChannelDetailScreen
import app.vraimo.ui.screens.ChannelsScreen
import app.vraimo.ui.screens.RecordingPlayerScreen
import app.vraimo.ui.screens.RecordingsScreen
import app.vraimo.ui.screens.SchedulesScreen
import app.vraimo.ui.screens.SettingsScreen
import app.vraimo.ui.theme.VIcons
import kotlinx.serialization.Serializable

@Serializable object ChannelsRoute
@Serializable data class ChannelRoute(val id: Int)
@Serializable object SchedulesRoute
@Serializable object RecordingsRoute
@Serializable data class RecordingRoute(val id: Int)
@Serializable object SettingsRoute

enum class Tab(val label: String, val icon: ImageVector, val route: Any) {
    Channels("Channels", VIcons.Channels, ChannelsRoute),
    Schedules("Schedules", VIcons.Schedules, SchedulesRoute),
    Recordings("Recordings", VIcons.Recordings, RecordingsRoute),
    Settings("Settings", VIcons.Settings, SettingsRoute),
}

fun NavDestination?.currentTab(): Tab? = when {
    this == null -> null
    hasRoute(ChannelsRoute::class) || hasRoute(ChannelRoute::class) -> Tab.Channels
    hasRoute(SchedulesRoute::class) -> Tab.Schedules
    hasRoute(RecordingsRoute::class) || hasRoute(RecordingRoute::class) -> Tab.Recordings
    hasRoute(SettingsRoute::class) -> Tab.Settings
    else -> null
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

/** Set while a screen shows full-screen video, so the shell hides its navigation. */
val LocalChromeHidden = compositionLocalOf<MutableState<Boolean>> { mutableStateOf(false) }

@Composable
fun HideChrome(hidden: Boolean) {
    val state = LocalChromeHidden.current
    DisposableEffect(hidden) {
        state.value = hidden
        onDispose { state.value = false }
    }
}

@Composable
fun VraimoNavHost(nav: NavHostController, modifier: Modifier = Modifier) {
    NavHost(nav, startDestination = ChannelsRoute, modifier = modifier) {
        composable<ChannelsRoute> {
            ChannelsScreen(onOpenChannel = { nav.navigate(ChannelRoute(it)) })
        }
        composable<ChannelRoute> { entry ->
            ChannelDetailScreen(
                channelId = entry.toRoute<ChannelRoute>().id,
                onBack = { nav.popBackStack() },
                onWatchRecording = { nav.navigate(RecordingRoute(it)) },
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
}
