// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

/**
 * Single-threaded attachment protocol. The platform owns automatic reconnection
 * after a disconnect, but it may never call back. A bounded watchdog gives control
 * back to the user. Every stale callback is tied to an expired ticket.
 */
internal class WorkspaceLink<T : Any, H : Any>(
    private val register: (Ticket<T>) -> Registration<H>,
    private val unbind: (H) -> Unit,
    private val schedule: (() -> Unit) -> (() -> Unit),
    private val state: (owner: T?, failed: Boolean) -> Unit,
) {
    data class Registration<H>(val handle: H, val bound: Boolean)
    interface Ticket<T> {
        fun ready(owner: T)
        fun detached()
        fun failed(retryable: Boolean)
    }

    private var active: Attempt? = null
    private var visible = false
    private var disposed = false
    private var oneRetry = true

    fun foreground() {
        if (disposed || visible) return
        visible = true
        if (active == null) retry() else active?.arm()
    }

    fun background() {
        visible = false
        active?.cancelAlarm()
    }

    fun retry() {
        if (!visible || disposed || active != null) return
        oneRetry = true
        attach()
    }

    fun close() {
        disposed = true
        visible = false
        active?.release()
        state(null, false)
    }

    private fun attach() {
        state(null, false)
        val attempt = Attempt()
        active = attempt
        val lease = register(attempt)
        if (active !== attempt) return release(lease)
        attempt.lease = lease
        if (lease.bound) attempt.arm() else attempt.failed(false)
    }

    private fun release(lease: Registration<H>) {
        try { unbind(lease.handle) } catch (_: IllegalArgumentException) {
            // A failed platform bind might not have installed a callback.
        }
    }

    private inner class Attempt : Ticket<T> {
        var lease: Registration<H>? = null
        private var attached = false
        private var cancel: (() -> Unit)? = null
        private var timer = 0L

        fun arm() {
            if (!visible || attached || cancel != null) return
            val id = ++timer
            cancel = schedule {
                if (id == timer && !attached && visible) failed(false)
            }
        }

        fun cancelAlarm() {
            ++timer
            cancel?.invoke()
            cancel = null
        }

        fun release() {
            active = null
            cancelAlarm()
            lease?.let { this@WorkspaceLink.release(it) }
            lease = null
        }

        override fun ready(owner: T) {
            if (active !== this) return
            attached = true
            oneRetry = true
            cancelAlarm()
            state(owner, false)
        }

        override fun detached() {
            if (active !== this) return
            attached = false
            state(null, false)
            arm()
        }

        override fun failed(retryable: Boolean) {
            if (active !== this) return
            release()
            if (visible && retryable && oneRetry) {
                oneRetry = false
                attach()
            } else state(null, true)
        }
    }
}
