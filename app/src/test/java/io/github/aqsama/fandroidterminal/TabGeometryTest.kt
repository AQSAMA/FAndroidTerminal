// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import org.junit.Assert.*
import org.junit.Test
import androidx.compose.ui.unit.dp
import io.github.aqsama.fandroidterminal.runtime.QuickKeyLayout

class TabGeometryTest {
    @Test fun ordinalsStayRecognizableInShortChrome() {
        assertEquals("#10", tabTitle("Terminal 10", true))
        assertEquals("Terminal 10", tabTitle("Terminal 10", false))
        assertEquals("Terminal logs", tabTitle("Terminal logs", true))
        assertEquals("Terminal ", tabTitle("Terminal ", true))
        assertEquals("shell", tabTitle("shell", true))
    }

    private val stock = QuickKeyLayout.parse(QuickKeyLayout.DEFAULT)
    private val keyWidths = QuickKeyLayout.supported.associateWith { 44.dp }
    private val arrows = listOf("Left", "Up", "Down", "Right")

    @Test fun compactDockKeepsAllSevenKeysStableAcrossTypingHeightChanges() {
        for (width in listOf(320, 338, 360)) {
            val full = planDockRows(stock, width.dp, 640.dp, keyWidths, hasKeyboard = true)
            val typing = planDockRows(stock, width.dp, 320.dp, keyWidths, hasKeyboard = true)
            assertEquals(full, typing)
            assertEquals((width - 49).dp, full.primaryWidth)
            assertEquals(listOf("Esc", "Tab", "Ctrl") + arrows, full.primary)
            assertEquals(stock.expanded, full.expanded)
            assertEquals(listOf(full.primary), dockKeyPages(full.primary, full.primaryWidth, full.primaryWidths(keyWidths)))
            assertTrue(full.keyboardInExpanded)
            assertTrue(full.arrows.isEmpty())
        }
    }

    @Test fun largeFontDoesNotPushATerminalKeyOntoAnotherPage() {
        val large = keyWidths + mapOf("Ctrl" to 78.dp, "Esc" to 70.dp, "Tab" to 70.dp)
        val rows = planDockRows(stock, 320.dp, 300.dp, large, hasKeyboard = true)
        assertTrue(rows.compactStockKeys)
        assertEquals(stock.always, rows.primary)
        assertEquals(listOf(stock.always), dockKeyPages(rows.primary, rows.primaryWidth, rows.primaryWidths(large)))
    }

    @Test fun landscapeUsesFullRowAndKeepsKeyboardButtonPinned() {
        val rows = planDockRows(stock, 740.dp, 320.dp, keyWidths, hasKeyboard = true)
        assertEquals(stock.always, rows.primary)
        assertEquals(stock.expanded, rows.expanded)
        assertFalse(rows.compactStockKeys)
        assertFalse(rows.keyboardInExpanded)
    }

    @Test fun narrowerThanTheSevenKeyBudgetNeverDropsConfiguredKeys() {
        val tall = planDockRows(stock, 295.dp, 640.dp, keyWidths, hasKeyboard = true)
        assertEquals(stock.always.dropLast(4), tall.primary)
        assertEquals(arrows, tall.arrows)
        val short = planDockRows(stock, 295.dp, 300.dp, keyWidths, hasKeyboard = true)
        assertEquals(stock.always, dockKeyPages(short.primary, short.primaryWidth, keyWidths).flatten())
        assertEquals(stock.expanded, short.expanded)
        assertFalse(tall.keyboardInExpanded)
    }

    @Test fun customRowsAndHiddenShortcutsRemainReachableInOrder() {
        val custom = QuickKeyLayout.parse("Ctrl Home Up Left PgUp PgDn Alt :: Down Right Tab")
        val rows = planDockRows(custom, 320.dp, 320.dp, keyWidths, hasKeyboard = true)
        assertEquals(custom.always, rows.primary)
        assertEquals(custom.expanded, rows.expanded)
        assertFalse(rows.keyboardInExpanded)
        assertFalse(rows.compactStockKeys)
        assertEquals(custom.always, dockKeyPages(rows.primary, rows.primaryWidth, keyWidths).flatten())
    }

    @Test fun activeWinsAndOverflowAlwaysFits() {
        for (size in 2..12) for (budget in 156..980 step 8) {
            val priority = (size - 1 downTo 0).toList()
            val widths = fitTabStrip(IntArray(size) { 104 }, IntArray(size) { 158 }, priority, budget, 52, 4)
            val count = widths.count { it > 0 }
            assertTrue(widths.last() > 0)
            assertTrue(widths.all { it in 0..158 })
            val total = widths.sum() + (count - 1) * 4 + if (count < size) 56 else 0
            assertTrue("budget $budget consumed $total", total <= budget)
        }
    }
}
