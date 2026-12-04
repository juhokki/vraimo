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

/** PlayerView with its built-in controls (touch on phones, D-pad on TV). */
@OptIn(UnstableApi::class)
@Composable
fun PlayerSurface(
    controller: PlaybackController,
    modifier: Modifier = Modifier,
    fullscreen: Boolean = false,
    onFullscreenChange: ((Boolean) -> Unit)? = null,
    requestFocus: Boolean = false,
    /** Follows the built-in controls showing and hiding (for buttons drawn over the video). */
    onControlsVisibilityChange: ((Boolean) -> Unit)? = null,
) {
    Box(modifier.background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    keepScreenOn = true
                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                    // After a failure the last frame stays behind the notice (spec CHD-13).
                    setKeepContentOnPlayerReset(true)
                    setShowNextButton(false)
                    setShowPreviousButton(false)
                    player = controller.player
                    if (requestFocus) {
                        isFocusable = true
                        post { requestFocus() }
                    }
                }
            },
            update = { view ->
                if (view.player !== controller.player) view.player = controller.player
                if (onFullscreenChange != null) {
                    view.setFullscreenButtonClickListener { onFullscreenChange(it) }
                    view.setFullscreenButtonState(fullscreen)
                } else {
                    view.setFullscreenButtonClickListener(null)
                }
                view.setControllerVisibilityListener(
                    onControlsVisibilityChange?.let { cb -> PlayerView.ControllerVisibilityListener { cb(it == android.view.View.VISIBLE) } },
                )
            },
            onRelease = { it.player = null },
        )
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
