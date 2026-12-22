// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.ui.unit.dp
import io.github.aqsama.fandroidterminal.runtime.QuickKeyLayout
import org.junit.Assert.*
import org.junit.Test

class TerminalModifiersTest {
    private fun verify(modifiers: TerminalModifiers, mask: Int) {
        assertEquals(mask, modifiers.mask())
        assertEquals(mask and 4 != 0, modifiers.isCtrlActive())
        assertEquals(mask and 2 != 0, modifiers.isAltActive())
        assertFalse(modifiers.isShiftActive())
    }

    @Test fun singleTapArmsOneKeyAndDoubleTapLocksUntilTappedAgain() {
        for ((key, mask) in listOf("Ctrl" to 4, "Alt" to 2)) {
            val modifiers = TerminalModifiers()
            modifiers.tap(key)
            verify(modifiers, mask)
            modifiers.clearTransients()
            verify(modifiers, 0)
            modifiers.tap(key)
            modifiers.tap(key)
            repeat(3) {
                modifiers.clearTransients()
                verify(modifiers, mask)
            }
            modifiers.tap(key)
            verify(modifiers, 0)
        }
    }

    @Test fun combinedChordIsConsumedAsOneKeyNotTwo() {
        val modifiers = TerminalModifiers()
        modifiers.tap("Alt")
        modifiers.tap("Ctrl")
        verify(modifiers, 6)
        modifiers.clearTransients()
        verify(modifiers, 0)
        modifiers.clearTransients()
        verify(modifiers, 0)
    }

    @Test fun locksRemainSessionLocalAndOutliveTheOtherArmedKey() {
        val first = TerminalModifiers()
        val second = TerminalModifiers()
        first.tap("Ctrl")
        first.tap("Ctrl")
        first.tap("Alt")
        verify(first, 6)
        first.clearTransients()
        verify(first, 4)
        verify(second, 0)
        second.tap("Alt")
        first.tap("Ctrl")
        verify(first, 0)
        verify(second, 2)
    }

    @Test fun alternatingKeysDoNotCountAsADoubleTap() {
        val modifiers = TerminalModifiers()
        modifiers.tap("Ctrl")
        modifiers.tap("Alt")
        modifiers.tap("Ctrl")
        verify(modifiers, 2)
        modifiers.clearTransients()
        verify(modifiers, 0)
    }

    @Test fun standardPhonePrimaryFitsWithTwoPinnedButtons() {
        val keys = QuickKeyLayout.parse(QuickKeyLayout.DEFAULT).always
        val widths = keys.associateWith { 44.dp }
        assertEquals(listOf(keys), dockKeyPages(keys, 314.dp, widths))
    }

    @Test fun longNamesFitWholePagesWithoutMovingTheControls() {
        val keys = listOf("Esc", "Delete", "Left", "PgDn", "~")
        val widths = keys.associateWith { if (it == "Delete") 80.dp else 44.dp }
        val viewport = 180.dp
        val pages = dockKeyPages(keys, viewport, widths)
        assertEquals(listOf(listOf("Esc", "Delete"), listOf("Left", "PgDn", "~")), pages)
        assertEquals(keys, pages.flatten())
        pages.forEach { page ->
            val occupied = page.fold(48.dp) { width, key -> width + widths.getValue(key) }
            assertTrue(occupied <= viewport)
        }
    }

    @Test fun rowWithNothingToShowNeedsNoPagingControl() {
        assertEquals(listOf(emptyList<String>()), dockKeyPages(emptyList(), 0.dp, emptyMap()))
    }

    @Test fun hidingKeysClearsLockedAndArmedModifiers() {
        val modifiers = TerminalModifiers()
        modifiers.tap("Ctrl")
        modifiers.tap("Ctrl")
        modifiers.tap("Alt")
        verify(modifiers, 6)
        modifiers.disarm()
        verify(modifiers, 0)
        modifiers.tap("Alt")
        modifiers.clearTransients()
        verify(modifiers, 0)
    }
}
