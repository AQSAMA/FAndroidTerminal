// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

/** One explicit native choice, scoped to one offline boot; no preference or saved state. */
internal class PackageRestart {
    private var consent: Int? = null

    fun confirm(generation: Int, review: UnkernelStopDialog) {
        consent = generation.takeIf { review == UnkernelStopDialog.Downloads }
    }

    fun clear() { consent = null }

    fun consume(generation: Int): Boolean {
        val current = consent
        clear()
        return current == generation
    }
}
