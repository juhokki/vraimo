package app.vraimo.ui.tv

import android.os.Handler
import android.os.Looper
import android.view.ViewConfiguration
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import app.vraimo.ui.theme.LocalIsTv

/**
 * TV: while [enabled] and the page is the current one, holding the remote's Back button runs [onHold] (spec CH-20);
 * a short press is Back as usual.
 *
 * Back reaches the app as a back gesture (pressed, then released), before any key handling, so this is the topmost
 * back handler: pressing starts a long-press timer, and releasing before it runs passes Back on to the handlers
 * below it.
 */
@Composable
fun HoldBack(enabled: Boolean, onHold: () -> Unit) {
    if (!LocalIsTv.current) return
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher ?: return
    val current by rememberUpdatedState(onHold)
    val callback = remember(dispatcher) { HoldBackCallback(dispatcher) }
    callback.onHold = { current() }
    val state by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val active = enabled && state.isAtLeast(Lifecycle.State.RESUMED)
    // Added again whenever it becomes active, so it is above the handlers the page added before.
    DisposableEffect(callback, active) {
        if (active) callback.attach()
        onDispose { callback.detach() }
    }
}

private class HoldBackCallback(private val dispatcher: OnBackPressedDispatcher) : OnBackPressedCallback(false) {
    var onHold: () -> Unit = {}

    private val main = Handler(Looper.getMainLooper())
    private var attached = false
    /** Between pressing and releasing Back: stays registered until released, even if the page goes meanwhile. */
    private var pressing = false
    private var fired = false
    private val fire = Runnable {
        fired = true
        onHold()
    }

    fun attach() {
        remove()
        attached = true
        isEnabled = true
        dispatcher.addCallback(this)
    }

    fun detach() {
        attached = false
        if (!pressing) release()
    }

    private fun release() {
        main.removeCallbacks(fire)
        isEnabled = false
        remove()
    }

    private fun ended() {
        pressing = false
        main.removeCallbacks(fire)
        if (!attached) release()
    }

    override fun handleOnBackStarted(backEvent: BackEventCompat) {
        pressing = true
        fired = false
        main.postDelayed(fire, ViewConfiguration.getLongPressTimeout().toLong())
    }

    override fun handleOnBackCancelled() = ended()

    override fun handleOnBackPressed() {
        val held = fired
        ended()
        if (held || !attached) return
        // A short press: Back as usual, by the handlers below this one.
        isEnabled = false
        try {
            dispatcher.onBackPressed()
        } finally {
            isEnabled = attached
        }
    }
}
