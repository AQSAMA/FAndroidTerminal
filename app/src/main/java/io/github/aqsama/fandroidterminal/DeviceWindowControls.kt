// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.delay

/** Foreground Activity policy only. No system settings, wake locks, or persisted preferences. */
internal class DeviceWindowControls(
    val canSetBrightness: Boolean,
    private val writeBrightness: (Float) -> Boolean,
    private val monotonicMillis: () -> Long,
) {
    var brightness by mutableStateOf<Float?>(null)
        private set
    var wakeUntilMillis by mutableLongStateOf(0L)
        private set
    val keepAwakeActive: Boolean get() = wakeUntilMillis > 0L

    private var resumed = false
    // A failed reset must not make the app forget that it left a window override installed.
    private var appliedBrightness = false

    fun resume() {
        resumed = true
        brightness?.let { requested ->
            if (!applyBrightness(requested)) {
                // We cannot claim the requested brightness is in effect. Keep a failed cleanup
                // marked as ours and allow explicit Reset or the next pause to retry it.
                if (!appliedBrightness || applyBrightness(SYSTEM)) brightness = null
            }
        }
    }

    fun pause() {
        resumed = false
        stopKeepAwake()
        if (appliedBrightness) applyBrightness(SYSTEM)
    }

    fun setBrightness(value: Float): Boolean {
        if (!resumed || !canSetBrightness || !value.isFinite()) return false
        val target = value.coerceIn(MIN_BRIGHTNESS, 1f)
        if (!applyBrightness(target)) return false
        brightness = target
        return true
    }

    fun resetBrightness(): Boolean {
        if (brightness == null && !appliedBrightness) return true
        if (!applyBrightness(SYSTEM)) return false
        brightness = null
        return true
    }

    fun startKeepAwake(): Boolean {
        if (!resumed) return false
        wakeUntilMillis = monotonicMillis() + KEEP_AWAKE_MS
        return true
    }

    fun stopKeepAwake() { wakeUntilMillis = 0L }

    fun remainingMillis(deadline: Long): Long = (deadline - monotonicMillis()).coerceAtLeast(0L)

    fun expireKeepAwake(deadline: Long) {
        if (wakeUntilMillis == deadline && remainingMillis(deadline) == 0L) stopKeepAwake()
    }

    private fun applyBrightness(value: Float): Boolean {
        if (!writeBrightness(value)) return false
        appliedBrightness = value != SYSTEM
        return true
    }

    companion object {
        const val MIN_BRIGHTNESS = 0.15f
        const val KEEP_AWAKE_MS = 10 * 60 * 1000L
        private const val SYSTEM = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    }
}

private fun Context.activityWindow(): Window? {
    var current: Context = this
    while (current !is Activity && current is ContextWrapper) {
        val base = current.baseContext
        if (base === current) return null
        current = base
    }
    return (current as? Activity)?.window
}

@Composable
internal fun rememberDeviceWindowControls(): DeviceWindowControls {
    val context = LocalContext.current
    val window = remember(context) { context.activityWindow() }
    val controls = remember(window) {
        DeviceWindowControls(window != null, { value ->
            if (window == null) false else runCatching {
                val attributes = window.attributes
                attributes.screenBrightness = value
                window.attributes = attributes
            }.isSuccess
        }, SystemClock::elapsedRealtime)
    }
    LifecycleResumeEffect(controls) {
        controls.resume()
        onPauseOrDispose { controls.pause() }
    }
    val deadline = controls.wakeUntilMillis
    LaunchedEffect(controls, deadline) {
        if (deadline > 0L) {
            while (true) {
                val remaining = controls.remainingMillis(deadline)
                if (remaining == 0L) break
                delay(remaining)
            }
            controls.expireKeepAwake(deadline)
        }
    }
    return controls
}
