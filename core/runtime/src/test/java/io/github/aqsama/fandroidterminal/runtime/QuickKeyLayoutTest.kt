// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime

import org.junit.Assert.*
import org.junit.Test

class QuickKeyLayoutTest {
    @Test fun legacyLayoutsPreserveEveryKeyAndMigrateWithoutConfusingPipeKey() {
        val old = "Esc Ctrl Alt Tab Up Down Left Right Home End PgUp PgDn Insert Delete / |"
        val layout = QuickKeyLayout.parse(old)
        assertEquals(listOf("Esc", "Ctrl", "Alt"), layout.always)
        assertEquals(old.split(' '), layout.always + layout.expanded)
        assertEquals(layout, QuickKeyLayout.parse(layout.encode()))
    }
    @Test fun deletingAllAlwaysKeysKeepsExpandedMembershipAndRoundTrips() {
        val layout = QuickKeyLayout(emptyList(), listOf("Tab", "Up", "|"))
        assertEquals(layout, QuickKeyLayout.parse(layout.encode()))
        assertEquals(QuickKeyLayout(emptyList(), emptyList()), QuickKeyLayout.parse("::"))
        assertThrows(IllegalArgumentException::class.java) { QuickKeyLayout.parse("Esc :: :: Tab") }
    }
    @Test fun movesReorderAndCrossRowsWithoutLosingOrDuplicatingKeys() {
        val original = QuickKeyLayout(listOf("Esc", "Ctrl", "Alt"), listOf("Up", "Tab"))
        val reordered = original.move("Alt", 0, "Ctrl")
        assertEquals(listOf("Esc", "Alt", "Ctrl"), reordered.always)
        val moved = reordered.move("Ctrl", 1, "Tab")
        assertEquals(listOf("Up", "Ctrl", "Tab"), moved.expanded)
        assertEquals(original.tokens.filter { it != "::" }.toSet(), moved.tokens.filter { it != "::" }.toSet())
        assertEquals(moved, QuickKeyLayout.parse(moved.encode()))
        assertEquals(moved, moved.move("Ctrl", 1, "Ctrl"))
        assertEquals(listOf("Esc", "Alt", "Ctrl"), moved.move("Ctrl", 0).always)
    }
    @Test fun movesSupportEmptyRowsAndRejectOverflowForNewKeys() {
        val layout = QuickKeyLayout(listOf("Esc"), emptyList()).move("Esc", 1)
        assertTrue(layout.always.isEmpty())
        assertEquals(listOf("Esc"), layout.expanded)
        val full = QuickKeyLayout(QuickKeyLayout.supported.take(16), emptyList())
        assertEquals(16, full.move(full.always.first(), 1).always.size + 1)
        assertThrows(IllegalArgumentException::class.java) { full.move(QuickKeyLayout.supported.last(), 1) }
    }

    @Test fun editingDefaultLayoutAndUndoRoundTripThroughTheStoredRepresentation() {
        val source = QuickKeyLayout.parse(QuickKeyLayout.DEFAULT)
        assertEquals(listOf("Esc", "Tab", "Ctrl", "Left", "Up", "Down", "Right"), source.always)
        val undo = source.encode()
        val edited = source.shift("Ctrl", -1).move("Alt", 0, "Left").remove("Tab").move("|", 1)
        assertEquals(listOf("Esc", "Ctrl", "Alt", "Left", "Up", "Down", "Right"), edited.always)
        assertEquals("|", edited.expanded.last())
        assertEquals(edited, QuickKeyLayout.parse(edited.encode()))
        assertEquals(source, QuickKeyLayout.parse(undo))
        assertTrue("Tab" in edited.available)
        assertFalse("|" in edited.available)
    }

    @Test fun everyAdjacentMoveCanBeReversedInEitherRow() {
        for (preset in listOf(QuickKeyLayout.DEFAULT, QuickKeyLayout.TERMUX)) {
            val layout = QuickKeyLayout.parse(preset)
            for (row in 0..1) {
                val keys = layout.row(row)
                assertSame(layout, layout.shift(keys.first(), -1))
                assertSame(layout, layout.shift(keys.last(), 1))
                for ((index, name) in keys.dropLast(1).withIndex()) {
                    val shifted = layout.shift(name, 1)
                    assertEquals(name, shifted.row(row)[index + 1])
                    assertEquals(layout.row(1 - row), shifted.row(1 - row))
                    assertEquals(layout, shifted.shift(name, -1))
                }
            }
        }
    }

    @Test fun malformedAndDuplicateTokensNeverCreateASecondAction() {
        assertEquals("Ctrl | :: Tab", QuickKeyLayout.parse(" Ctrl  | Ctrl :: | Tab Tab  ").encode())
        assertEquals(":: Tab", QuickKeyLayout.parse(":: Tab").encode())
        assertThrows(IllegalArgumentException::class.java) { QuickKeyLayout.parse("Esc :: Enter") }
        assertThrows(IllegalArgumentException::class.java) { QuickKeyLayout.parse("Esc ".repeat(17)) }
        assertThrows(IllegalArgumentException::class.java) { QuickKeyLayout(listOf("Esc"), listOf("Esc")) }
        assertThrows(IllegalArgumentException::class.java) { QuickKeyLayout.parse("::").move("Esc", 2) }
    }

    @Test fun oldNonModifierFirstLayoutsSplitAtSevenWithoutReordering() {
        val old = "Tab / Down | Left Home Up Right PgUp"
        val layout = QuickKeyLayout.parse(old)
        assertEquals(old.split(' ').take(7), layout.always)
        assertEquals(listOf("Right", "PgUp"), layout.expanded)
        assertEquals(layout, QuickKeyLayout.parse(layout.encode()))
    }
}
