// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.terminal

import android.content.Context
import android.content.res.Resources
import android.graphics.Typeface
import java.util.concurrent.ConcurrentHashMap

/** Persist stable IDs, never generated resource numbers. Bundled fonts are OFL licensed. */
data class TerminalFont(val id: String, val name: String, val resource: Int?)

object TerminalFonts {
    val default = TerminalFont("JetBrainsMono", "JetBrains Mono", R.font.jetbrains_mono)
    val all = listOf(
        default,
        TerminalFont("FiraCode", "Fira Code", R.font.fira_code),
        TerminalFont("IBMPlexMono", "IBM Plex Mono", R.font.ibm_plex_mono),
        TerminalFont("System", "System mono", null),
    )
    private val catalog = all.associateBy(TerminalFont::id)
    private val loaded = ConcurrentHashMap<Int, Typeface>()

    fun get(id: String?): TerminalFont = catalog[id] ?: default

    fun typeface(context: Context, id: String?): Typeface {
        val resource = get(id).resource ?: return Typeface.MONOSPACE
        // Never cache a fallback as the real font, nor retain an Activity in the cache.
        return try {
            loaded.computeIfAbsent(resource) { context.resources.getFont(it) }
        } catch (_: Resources.NotFoundException) {
            Typeface.MONOSPACE
        }
    }
}
