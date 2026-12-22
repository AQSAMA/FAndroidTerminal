// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.terminal

import org.junit.Assert.*
import org.junit.Test

class TerminalPaintsTest {
    private fun scheme(seed: Int) = TerminalScheme("id", "Palette", true, seed, 0, seed, IntArray(16) { it })

    @Test fun switchingTwoEnginesNeedsOnlyTheTwoInitialPaints() {
        val paints = TerminalPaints()
        val engines = listOf(Any(), Any())
        val theme = scheme(1)
        var applications = 0
        repeat(1_000) { paints.apply(engines[it % 2], theme) { applications++ } }
        assertEquals(2, applications)
        paints.apply(engines.first(), scheme(2)) { applications++ }
        assertEquals(3, applications)
    }

    @Test fun equalButDistinctEnginesNeverShareAResult() {
        val paints = TerminalPaints()
        val first = listOf(1)
        val second = listOf(1)
        assertEquals(first, second)
        val theme = scheme(1)
        var applications = 0
        paints.apply(first, theme) { applications++ }
        paints.apply(second, theme) { applications++ }
        assertEquals(2, applications)
    }

    @Test fun failedApplicationInvalidatesBothPalettes() {
        val paints = TerminalPaints()
        val engine = Any()
        val theme = scheme(1)
        paints.apply(engine, theme) {}
        assertThrows(IllegalStateException::class.java) {
            paints.apply(engine, scheme(2)) { error("Failed between writes") }
        }
        var retried = false
        paints.apply(engine, theme) { retried = true }
        assertTrue(retried)
    }
}
