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
