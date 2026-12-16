// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.linux.PackageMetadata
import io.github.aqsama.fandroidterminal.sessions.GuestDefaultValues

/**
 * Null overrides follow storage. A concrete empty package string is meaningful:
 * do not install anything, even if the global plan contains packages.
 */
internal data class DefaultsEdits(
    val profile: String? = null,
    val inherit: Boolean? = null,
    val shell: String? = null,
    val directory: String? = null,
) {
    fun applyTo(saved: GuestDefaultValues, global: Boolean): GuestDefaultValues {
        val useGlobal = !global && (inherit ?: (saved.profile == null))
        return GuestDefaultValues(
            if (useGlobal) null else profile ?: saved.profile.orEmpty(),
            (shell ?: saved.shell)?.ifBlank { null },
            (directory ?: saved.directory)?.ifBlank { null },
        )
    }
}

internal fun validDefaultPath(path: String?) = path == null ||
    (path.startsWith('/') && path.length <= 4096 && path.none(Char::isISOControl))

internal fun packagePlan(text: String): List<String>? {
    if (text.length > 16_384) return null
    return try { PackageMetadata.names(text) } catch (_: IllegalArgumentException) { null }
}

/** Only use shared package names for a plan inherited by both apk and apt. */
internal fun developmentPackages(manager: String?): String = when (manager) {
    "apt" -> "git curl python3 python3-venv build-essential"
    "apk" -> "git curl python3 py3-pip build-base"
    else -> "git curl python3"
}

/** Append missing packages without normalizing away the user's spaces, lines or order. */
internal fun extendPlan(text: String, preset: String): String? {
    val existing = packagePlan(text) ?: return null
    val additions = preset.split(' ').filterNot { it in existing }
    if (additions.isEmpty()) return null
    val result = (if (text.isBlank()) "" else "$text ") + additions.joinToString(" ")
    return result.takeIf { packagePlan(it) != null }
}

/** Index visible labels, not the user's command text. Ignore Arabic vowel marks and tatweel. */
private fun String.searchKey() = lowercase().filterNot {
    it == '\u0640' || it in '\u064b'..'\u065f' || it == '\u0670' || it in '\u2066'..'\u2069'
}.replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')

internal class SettingsQuery(input: String) {
    private val terms = input.take(256).searchKey().split(Regex("\\s+")).filter(String::isNotEmpty)
    val empty get() = terms.isEmpty()

    /** Return a matching detail to show the user which control lives on that page. */
    fun match(heading: String, summary: String, controls: List<String>): String? {
        if (empty) return summary
        val main = "$heading $summary".searchKey()
        val missing = terms.filterNot { it in main }
        if (missing.isEmpty()) return summary
        val labels = controls.map { it.searchKey() }
        if (!missing.all { term -> labels.any { term in it } }) return null
        return controls.filterIndexed { index, _ -> missing.any { it in labels[index] } }
            .take(2).joinToString(" · ")
    }
}
