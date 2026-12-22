// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.terminal

import org.junit.Assert.*
import org.junit.Test

class TerminalCatalogTest {
    @Test fun paletteIsIsolatedFromCallerAndEmulatorMutation() {
        val supplied = IntArray(16) { it }
        val scheme = TerminalScheme("test", "Test", true, 0, 0, 0, supplied)
        supplied.fill(-1)
        scheme.enginePalette().fill(-2)
        assertEquals((0..15).toList(), scheme.ansi)
    }

    @Test fun restoredIdsResolveAndMissingIdsFallBackWithoutChangingAnsiOrder() {
        assertSame(TerminalSchemes.default, TerminalSchemes.get("removed"))
        assertSame(TerminalFonts.default, TerminalFonts.get(null))
        TerminalFonts.all.forEach { assertSame(it, TerminalFonts.get(it.id)) }
        TerminalSchemes.all.forEach {
            assertSame(it, TerminalSchemes.get(it.id))
            assertTrue(it.enginePalette().all { color -> color ushr 24 == 255 })
            assertNotEquals(it.foreground, it.background)
        }
    }
}
