package app.vraimo.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Alignment
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import app.vraimo.ui.components.VideoLoading
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import app.vraimo.ui.components.PlayerScaffold

/**
 * The video picture only; the controls are drawn in Compose (PlayerScaffold). The loading indicator (spec PC-08)
 * shows while the player buffers or reconnects, or while [loading] (e.g. restarting live TV).
 */
@OptIn(UnstableApi::class)
@Composable
fun PlayerSurface(controller: PlaybackController, modifier: Modifier = Modifier, loading: Boolean = false) {
    val buffering by controller.buffering.collectAsStateWithLifecycle()
    val reconnecting by controller.reconnecting.collectAsStateWithLifecycle()
    Box(modifier.background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    keepScreenOn = true
                    useController = false
                    isFocusable = false
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                    // After a failure the last frame stays behind the notice (spec CHD-13).
                    setKeepContentOnPlayerReset(true)
                    player = controller.player
                }
            },
            update = { view -> if (view.player !== controller.player) view.player = controller.player },
            onRelease = { it.player = null },
        )
        if (loading || buffering || reconnecting) VideoLoading(Modifier.align(Alignment.Center))
    }
}

private fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Immersive landscape while [enabled]; Back leaves full screen. */
@Composable
fun FullscreenEffect(enabled: Boolean, onExit: () -> Unit) {
    val activity = LocalContext.current.findActivity() ?: return
    BackHandler(enabled) { onExit() }
    DisposableEffect(enabled) {
        val window = activity.window
        val insets = WindowCompat.getInsetsController(window, window.decorView)
        if (enabled) {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insets.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (enabled) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                insets.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }
}
