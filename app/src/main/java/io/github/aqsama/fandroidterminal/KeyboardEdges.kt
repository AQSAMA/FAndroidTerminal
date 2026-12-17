// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

/** A system dismissal applies only to the last request the window actually showed.
 * Losing window focus is not an Android Back event. This state belongs to one PTY. */
internal class KeyboardEdges {
    private var shownRequest: Int? = null

    fun dismissed(enabled: Boolean, visible: Boolean, focused: Boolean, request: Int): Boolean {
        if (!enabled) {
            shownRequest = null
            return true
        }
        if (!focused) return false
        val previous = shownRequest
        shownRequest = if (visible) request else null
        return !visible && previous == request
    }
}

/** Pair only the down and up belonging to this editor. Gestures and IME Back
 * stay entirely with the platform and registered callbacks. No delayed pop. */
internal class HardwareNavigation {
    private var pressed: Int? = null
    fun back(action: Int, repeat: Int, device: Int, cancelled: Boolean, enabled: Boolean, pop: () -> Unit): Boolean {
        if (action == android.view.KeyEvent.ACTION_DOWN && repeat == 0) {
            pressed = device.takeIf { enabled && !cancelled }
        }
        if (pressed != device) return false
        if (action == android.view.KeyEvent.ACTION_UP) {
            pressed = null
            if (enabled && !cancelled) pop()
        }
        return true
    }
}
