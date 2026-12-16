// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import org.junit.Assert.*
import org.junit.Test
import androidx.compose.ui.unit.dp

class TabGeometryTest {
    @Test fun ordinalsStayRecognizableInShortChrome() {
        assertEquals("#10", tabTitle("Terminal 10", true))
        assertEquals("Terminal 10", tabTitle("Terminal 10", false))
        assertEquals("Terminal logs", tabTitle("Terminal logs", true))
        assertEquals("Terminal ", tabTitle("Terminal ", true))
        assertEquals("shell", tabTitle("shell", true))
    }

    @Test fun historyOnTheFirstPageWhenTyping() {
        val widths = listOf("Esc", "Tab", "Ctrl", "Up", "Down").associateWith { 44.dp }
        assertEquals(listOf("Esc", "Tab", "Ctrl", "Up", "Down"), historyStrip(223.dp, widths))
        assertEquals(listOf("Ctrl", "Up", "Down"), historyStrip(175.dp, widths))
        assertEquals(listOf("Up", "Down"), historyStrip(88.dp, widths))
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
