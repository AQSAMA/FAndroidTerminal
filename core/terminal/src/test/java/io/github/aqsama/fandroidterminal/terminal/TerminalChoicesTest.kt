// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.terminal

import org.junit.Assert.*
import org.junit.Test

class TerminalChoicesTest {
    @Test fun fallbackIsIndependentOfPickerOrderAndMutableInputs() {
        val imported = mutableListOf("System", "FiraCode")
        val choices = TerminalChoices("FiraCode", imported) { it }
        imported.clear()
        assertEquals(listOf("System", "FiraCode"), choices.all)
        assertEquals("FiraCode", choices.resolve("retired"))
        assertEquals("System", choices.resolve("System"))
        assertEquals("FiraCode", choices.resolve(null))
    }

    @Test fun duplicateOrMissingIdsCannotSilentlyRetargetSavedChoices() {
        for (invalid in listOf(listOf("A", "A"), listOf("A", " "), listOf("B"))) {
            assertThrows(IllegalArgumentException::class.java) { TerminalChoices("A", invalid) { it } }
        }
    }

    @Test fun rendererAndPickerUseTheSameOrderButNeverTheSameWritableBuffer() {
        for (scheme in TerminalSchemes.all) {
            val first = scheme.enginePalette()
            val second = scheme.enginePalette()
            first.reverse()
            assertEquals(scheme.ansi, second.toList())
            assertArrayEquals(second, scheme.enginePalette())
        }
    }
}
