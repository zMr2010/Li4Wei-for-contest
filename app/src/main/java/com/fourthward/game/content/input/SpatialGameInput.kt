package com.fourthward.game.content.input

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import android.view.ViewTreeObserver
import android.view.Window
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.fourthward.game.core.InputControllerState
import com.fourthward.game.core.InputFrame
import com.fourthward.game.core.InputState
import com.pico.spatial.tracking.DataProvider
import com.pico.spatial.tracking.controller.ControllerTrackingData
import com.pico.spatial.tracking.controller.ControllerTrackingProvider
import java.util.concurrent.atomic.AtomicReference

/**
 * Native Full Stage input. Install GameInputSurface inside every AttachmentPanel, since each
 * native attachment owns an Android input window independent of the Activity's main window.
 * Controller Y/B are deliberately unmapped: SDK 6.2.8 reserves them for system Back.
 */
class SpatialGameInput {
    private val state = InputState()
    private val provider = ControllerTrackingProvider()
    private data class PoseSample(val data: ControllerTrackingData, val atNanos: Long)
    private val pose = AtomicReference<PoseSample?>(null)
    @Volatile private var running = false
    @Volatile private var focused = false
    private var mainWindowFocused = false
    private val focusedSurfaces = mutableSetOf<Any>()
    private var listening = false

    private val poseListener = DataProvider.DataListener<ControllerTrackingData> {
        if (running) pose.set(PoseSample(it, java.lang.System.nanoTime()))
    }
    private val actionListener = ControllerTrackingProvider.ControllerActionListener { action ->
        if (running && focused) {
            val now = java.lang.System.nanoTime()
            val tracked = pose.get()?.takeIf { now - it.atNanos in 0L..350_000_000L }?.data
            state.controller(
                InputControllerState(
                    leftConnected = tracked?.left != null,
                    rightConnected = tracked?.right != null,
                    leftX = action.left.thumbstickValue.x.toDouble(),
                    leftY = action.left.thumbstickValue.y.toDouble(),
                    rightX = action.right.thumbstickValue.x.toDouble(),
                    menu = action.left.xButtonPressed,
                    activate = action.right.aButtonPressed || action.right.triggerPressed,
                    reset = action.right.gripPressed,
                    reference = action.left.gripPressed,
                    restart = action.left.thumbstickPressed,
                    nextLevel = action.right.thumbstickPressed,
                    selectNext = action.left.triggerPressed,
                ), now,
            )
        }
    }

    fun start() {
        if (running) return
        running = true
        state.setEnabled(focused)
        try {
            provider.addListener(poseListener)
            provider.addControllerActionListener(actionListener)
            listening = true
            val result = provider.start()
            Log.i(TAG, "Controller input start=$result support=${provider.supportState}")
        } catch (error: Exception) {
            stopProvider()
            Log.w(TAG, "Controller input unavailable", error)
        }
    }

    fun stop() {
        running = false
        state.setEnabled(false)
        stopProvider()
    }

    fun setWindowFocused(value: Boolean) {
        mainWindowFocused = value
        updateFocus()
    }

    internal fun setSurfaceFocused(owner: Any, value: Boolean) {
        if (value) focusedSurfaces.add(owner) else focusedSurfaces.remove(owner)
        updateFocus()
    }

    private fun updateFocus() {
        focused = mainWindowFocused || focusedSurfaces.isNotEmpty()
        state.setEnabled(running && focused)
    }

    fun frame(deltaSeconds: Double): InputFrame {
        val now = java.lang.System.nanoTime()
        val sample = pose.get()
        if (!listening || provider.state != DataProvider.State.STARTED || sample == null ||
            now - sample.atNanos !in 0L..350_000_000L
        ) state.controller(null, now)
        return state.frame(deltaSeconds, now)
    }

    private fun stopProvider() {
        // Remove both callbacks, including a partially completed start.
        runCatching { provider.removeControllerActionListener(actionListener) }
        runCatching { provider.removeListener(poseListener) }
        if (listening) runCatching { provider.stop() }
        listening = false
        pose.set(null)
        state.controller(null, java.lang.System.nanoTime())
    }

    private companion object { const val TAG = "FourthwardInput" }
}

/**
 * Call once in HomeStage, outside AttachmentPanel. The actual Stage host Activity comes from its
 * LocalView (the SDK creates it with ComponentActivity.setContent), never from a launch stub.
 * This covers the Activity's window. GameInputSurface additionally covers native attachment
 * windows, which dispatch directly to their own Compose owners and bypass this callback.
 */
@Composable
fun StageGameInput(input: SpatialGameInput) {
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(view, lifecycleOwner, input) {
        val activity = requireNotNull(view.context.findActivity()) { "Stage input requires an Activity host" }
        val window = activity.window
        val previous = requireNotNull(window.callback) { "Stage host has no Window.Callback" }
        var installed = true
        val callback = object : Window.Callback by previous {
            override fun onWindowFocusChanged(hasFocus: Boolean) {
                if (installed) input.setWindowFocused(hasFocus)
                previous.onWindowFocusChanged(hasFocus)
            }
        }
        window.callback = callback
        fun resume() {
            input.setWindowFocused(view.hasWindowFocus())
            input.start()
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> resume()
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> input.stop()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) resume()
        onDispose {
            installed = false
            lifecycleOwner.lifecycle.removeObserver(observer)
            input.stop()
            if (window.callback === callback) window.callback = previous
        }
    }
}

/** Track attachment focus so a system overlay reliably suspends controller input. */
@Composable
fun GameInputSurface(
    input: SpatialGameInput,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val view = LocalView.current
    val owner = remember { Any() }
    DisposableEffect(view, input, owner) {
        val observer = view.viewTreeObserver
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
            input.setSurfaceFocused(owner, hasFocus)
        }
        observer.addOnWindowFocusChangeListener(listener)
        input.setSurfaceFocused(owner, view.hasWindowFocus())
        onDispose {
            if (observer.isAlive) observer.removeOnWindowFocusChangeListener(listener)
            input.setSurfaceFocused(owner, false)
        }
    }
    Box(modifier, content = content)
}

private fun Context.findActivity(): Activity? {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        val next = current.baseContext
        if (next === current) break
        current = next
    }
    return current as? Activity
}
