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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.vraimo.ui.theme.VType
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
 * shows while the player buffers or reconnects, or while [loading] (e.g. restarting live TV). With [errorMessages]
 * (the full players), a stream error playback carries on from shows briefly below it (spec CHD-13).
 */
@OptIn(UnstableApi::class)
@Composable
fun PlayerSurface(
    controller: PlaybackController,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    errorMessages: Boolean = false,
) {
    val buffering by controller.buffering.collectAsStateWithLifecycle()
    val reconnecting by controller.reconnecting.collectAsStateWithLifecycle()
    val errorMessage by controller.errorMessage.collectAsStateWithLifecycle()
    val active by controller.active.collectAsStateWithLifecycle()
    Box(modifier.background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    useController = false
                    isFocusable = false
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                    // After a failure the last frame stays behind the notice (spec CHD-13).
                    setKeepContentOnPlayerReset(true)
                    player = controller.player
                }
            },
            update = { view ->
                if (view.player !== controller.player) view.player = controller.player
                // Paused, the screen saver may start (spec PC-09).
                view.keepScreenOn = active || loading
            },
            onRelease = { it.player = null },
        )
        if (loading || buffering || reconnecting) VideoLoading(Modifier.align(Alignment.Center))
        val message = errorMessage
        if (errorMessages && message != null) {
            Text(
                message,
                Modifier
                    .align(Alignment.Center)
                    .offset(y = 56.dp)
                    .padding(horizontal = 16.dp)
                    .background(Color.Black.copy(alpha = 0.75f), RoundedCornerShape(50))
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                color = Color.White,
                style = VType.Small,
                textAlign = TextAlign.Center,
            )
        }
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
