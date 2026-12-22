// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.ui.unit.dp
import io.github.aqsama.fandroidterminal.runtime.QuickKeyLayout
import org.connectbot.terminal.VTermKey
import org.junit.Assert.*
import org.junit.Test

class DockInputContractTest {
    @Test fun lockingHasAnExclusiveDeadlineAndNeverCrossesAnotherChord() {
        var now = 10L
        val keys = TerminalModifiers { now }
        keys.tap("Ctrl")
        now += 400
        keys.tap("Ctrl")
        assertEquals(0, keys.mask())
        keys.tap("Alt")
        now += 399
        keys.tap("Alt")
        keys.tap("Ctrl")
        keys.clearTransients()
        assertEquals(2, keys.mask())
        keys.tap("Ctrl")
        keys.clearTransients()
        assertEquals(2, keys.mask())
        keys.set("Alt", TerminalModifiers.KeyState.Off)
        keys.set("Ctrl", TerminalModifiers.KeyState.Locked)
        keys.clearTransients()
        assertEquals(4, keys.mask())
    }

    @Test fun pageAndModifierGesturesNeverBecomeTerminalCharacters() {
        val modifiers = TerminalModifiers()
        val delivered = mutableListOf<Pair<String, Int>>()
        var taps = 0
        fun input(enabled: Boolean) = KeyInput(enabled, modifiers, { taps++ }) {
            delivered += it to modifiers.mask()
            modifiers.clearTransients()
        }
        val disabled = input(false)
        disabled.press("Ctrl")
        disabled.press("Esc")
        assertEquals(0, taps)
        val live = input(true)
        listOf("Alt", "Ctrl", "|", "Up", "~").forEach(live::press)
        assertEquals(listOf("|" to 6, "Up" to 0, "~" to 0), delivered)
        assertEquals(5, taps)
        val special = QuickKeyLayout.supported.filter { quickKeyCode(it) == null }.toSet()
        assertEquals(setOf("Ctrl", "Alt", "/", "-", "|", "~"), special)
        assertEquals(VTermKey.LEFT, quickKeyCode("Left"))
        assertEquals(VTermKey.RIGHT, quickKeyCode("Right"))
    }

    @Test fun pagesAreLosslessEvenWhenOnlyOneEnlargedLegendCanFit() {
        val keys = QuickKeyLayout.parse(QuickKeyLayout.TERMUX).always + listOf("Delete", "Insert")
        val widths = keys.associateWith { if (it.length >= 4) 127.dp else 48.dp }
        for (width in 48..720) {
            val pages = dockKeyPages(keys, width.dp, widths)
            assertEquals(keys, pages.flatten())
            for (page in pages) {
                val budget = if (pages.size > 1) width.dp - 48.dp else width.dp
                assertTrue(page.size == 1 || page.dockWidth(widths) <= budget)
            }
        }
    }

    @Test fun emptyPrimaryIsDeliberateAndNeverPromotesSecondaryKeys() {
        val layout = QuickKeyLayout.parse(":: Alt | Home")
        val widths = layout.expanded.associateWith { 48.dp }
        val plan = planDockRows(layout, 820.dp, 300.dp, widths, true)
        assertTrue(plan.visiblePrimary(widths, wide = true, open = false).isEmpty())
        assertEquals(layout.expanded, plan.expanded)
    }

    @Test fun draftLimitIsBytesNotUnicodeUnits() {
        assertTrue(fitsDockDraft("د".repeat(4096)))
        assertFalse(fitsDockDraft("د".repeat(4096) + "a"))
        assertTrue(fitsDockDraft("🚀".repeat(2048)))
        assertFalse(fitsDockDraft("a".repeat(8193)))
    }
}
