// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.terminal

import java.lang.ref.WeakReference

/**
 * Main-thread, per-workspace palette ownership. A new input View does not
 * imply a new emulator. Reapplying an identical scheme at every switch makes
 * termlib invalidate the entire display twice, and resets guest-selected colors.
 */
class TerminalPaints {
    private class Entry(engine: Any, var scheme: TerminalScheme) : WeakReference<Any>(engine)
    private val attached = mutableListOf<Entry>()

    internal fun apply(engine: Any, scheme: TerminalScheme, paint: () -> Unit) {
        val iterator = attached.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val current = entry.get()
            if (current === engine) {
                if (entry.scheme === scheme) return
                // A failure may have installed half a palette. Neither the old
                // nor the new choice can be considered current until success.
                iterator.remove()
            } else if (current == null) iterator.remove()
        }
        paint()
        attached += Entry(engine, scheme)
    }
}
