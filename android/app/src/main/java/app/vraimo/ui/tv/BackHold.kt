package app.vraimo.ui.tv

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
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
 * Back reaches the app in one of two ways, depending on the Android version and whether predictive back is on:
 * - as a back gesture (started, then invoked), before any key handling: this is the topmost back handler, pressing
 *   starts a long-press timer, and releasing before it runs passes Back on to the handlers below it;
 * - as key events, which the activity passes to [dispatchHoldBackKey]: pressing starts the same timer, and the
 *   release after a hold is consumed, so it isn't also a Back press.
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

/** The hold handler of the current page, for Back key events; the one Back was pressed on, until it is released. */
private var activeHold: HoldBackCallback? = null
private var keyHold: HoldBackCallback? = null

/**
 * For the activity's onKeyDown and onKeyUp: true when the event was a hold of Back (or its release) and is consumed.
 * Only seen when Back arrives as key events, not as a back gesture.
 */
fun dispatchHoldBackKey(event: KeyEvent): Boolean {
    if (event.keyCode != KeyEvent.KEYCODE_BACK) return false
    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) keyHold = activeHold
    val hold = keyHold ?: return false
    if (event.action == KeyEvent.ACTION_UP) keyHold = null
    return hold.onKey(event)
}

private class HoldBackCallback(private val dispatcher: OnBackPressedDispatcher) : OnBackPressedCallback(false) {
    var onHold: () -> Unit = {}

    private val main = Handler(Looper.getMainLooper())
    private var attached = false
    /** Between pressing and releasing Back: stays registered until released, even if the page goes meanwhile. */
    private var pressing = false
    private var fired = false
    private var pressedAt = 0L
    private val fire = Runnable {
        fired = true
        onHold()
    }

    fun attach() {
        remove()
        attached = true
        isEnabled = true
        dispatcher.addCallback(this)
        activeHold = this
    }

    fun detach() {
        attached = false
        if (activeHold === this) activeHold = null
        if (!pressing) release()
    }

    /**
     * Back as key events: down starts the timer. The system's long-press repeat, or a release after as long, is a
     * hold too, even if the timer hasn't run yet. After a hold, the repeats and the release are consumed.
     */
    fun onKey(event: KeyEvent): Boolean {
        val long = event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout()
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) started() else if (event.isLongPress || long) hold()
                fired
            }
            KeyEvent.ACTION_UP -> {
                if (pressing && long && !event.isCanceled) hold()
                val held = fired && !event.isCanceled
                ended()
                // A short press goes on to the activity, whose Back reaches handleOnBackPressed below.
                held
            }
            else -> false
        }
    }

    private fun hold() {
        if (!pressing || fired) return
        main.removeCallbacks(fire)
        fire.run()
    }

    private fun started() {
        pressing = true
        fired = false
        pressedAt = SystemClock.uptimeMillis()
        main.removeCallbacks(fire)
        main.postDelayed(fire, ViewConfiguration.getLongPressTimeout().toLong())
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

    override fun handleOnBackStarted(backEvent: BackEventCompat) = started()

    override fun handleOnBackCancelled() = ended()

    override fun handleOnBackPressed() {
        if (pressing && SystemClock.uptimeMillis() - pressedAt >= ViewConfiguration.getLongPressTimeout()) hold()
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
