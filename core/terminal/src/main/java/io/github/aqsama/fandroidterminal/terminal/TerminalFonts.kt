// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.terminal

import android.content.Context
import android.content.res.Resources
import android.graphics.Typeface

/** Preferences store an id, not an APK resource number. A null resource means platform mono. */
data class TerminalFont(val id: String, val name: String, val resource: Int?)

object TerminalFonts {
    // Keep OFL-licensed bundled faces in picker order, independent of the fallback choice.
    private val faces = TerminalChoices(
        defaultId = "JetBrainsMono",
        choices = listOf(
            TerminalFont("JetBrainsMono", "JetBrains Mono", R.font.jetbrains_mono),
            TerminalFont("FiraCode", "Fira Code", R.font.fira_code),
            TerminalFont("IBMPlexMono", "IBM Plex Mono", R.font.ibm_plex_mono),
            TerminalFont("System", "System mono", null),
        ),
        id = TerminalFont::id,
    )

    val all get() = faces.all
    val default get() = faces.default
    fun get(id: String?): TerminalFont = faces.resolve(id)

    fun typeface(context: Context, id: String?): Typeface {
        // The surface remembers its active face. Android caches bundled fonts by asset;
        // a second process-wide cache keyed by resource number can cross resource contexts.
        val face = get(id)
        val font = face.resource ?: return Typeface.MONOSPACE
        return try {
            context.resources.getFont(font)
        } catch (_: Resources.NotFoundException) {
            Typeface.MONOSPACE
        }
    }
}
