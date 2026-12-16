// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime

import org.junit.Assert.*
import org.junit.Test

class QuickKeyLayoutTest {
    private fun assertStored(layout: QuickKeyLayout) {
        assertEquals(layout, QuickKeyLayout.parse(layout.encode()))
        val keys = layout.always + layout.expanded
        assertEquals(keys.distinct(), keys)
        assertEquals(QuickKeyLayout.supported - keys.toSet(), layout.available.toSet())
        for (row in 0..1) layout.row(row).forEach { assertEquals(row, layout.rowOf(it)) }
    }

    @Test fun legacyMigrationAndExplicitRowsHaveStableCanonicalEncodings() {
        val cases = mapOf(
            "Esc Ctrl Alt Tab Up Down Left Right Home End PgUp PgDn Insert Delete / |" to
                "Esc Ctrl Alt :: Tab Up Down Left Right Home End PgUp PgDn Insert Delete / |",
            "Alt Esc Ctrl Tab" to "Alt Esc Ctrl :: Tab",
            "Tab / Down | Left Home Up Right PgUp" to "Tab / Down | Left Home Up :: Right PgUp",
            " Ctrl  | Ctrl :: | Tab Tab  " to "Ctrl | :: Tab",
            ":: Tab Up |" to ":: Tab Up |",
            ":: Tab" to ":: Tab",
            "Esc" to "Esc ::",
            "::" to "::",
        )
        cases.forEach { (source, expected) ->
            val layout = QuickKeyLayout.parse(source)
            assertEquals(source, expected, layout.encode())
            assertStored(layout)
        }
    }

    @Test fun dragAnchorsAndCrossRowMovesPreserveEveryAction() {
        val source = QuickKeyLayout.parse("Esc Ctrl Alt :: Up Tab")
        val reordered = source.move("Alt", 0, "Ctrl")
        val crossed = reordered.move("Ctrl", 1, "Tab")
        assertEquals("Esc Alt Ctrl :: Up Tab", reordered.encode())
        assertEquals("Esc Alt :: Up Ctrl Tab", crossed.encode())
        assertSame(crossed, crossed.move("Ctrl", 1, "Ctrl"))
        assertEquals(reordered, crossed.move("Ctrl", 0))
        assertEquals(":: Esc", QuickKeyLayout.parse("Esc").move("Esc", 1).encode())
        listOf(reordered, crossed).forEach(::assertStored)
    }

    @Test fun editingAPresetDoesNotMutateItsUndoSnapshot() {
        val initial = QuickKeyLayout.parse(QuickKeyLayout.DEFAULT)
        val saved = initial.encode()
        assertEquals("Esc Tab Ctrl Left Up Down Right", initial.always.joinToString(" "))
        val changed = initial.shift("Ctrl", -1).move("Alt", 0, "Left").remove("Tab").move("|", 1)
        assertEquals("Esc Ctrl Alt Left Up Down Right :: / - Home End PgUp PgDn |", changed.encode())
        assertStored(changed)
        assertEquals(initial, QuickKeyLayout.parse(saved))
        assertSame(changed, changed.shift("Tab", 1))
    }

    @Test fun adjacentMovesAgreeWithAnIndependentSwapInBothDirections() {
        for (preset in listOf(QuickKeyLayout.DEFAULT, QuickKeyLayout.TERMUX)) {
            val layout = QuickKeyLayout.parse(preset)
            for (row in 0..1) {
                val keys = layout.row(row)
                for ((index, key) in keys.withIndex()) for (delta in listOf(-1, 1)) {
                    val result = layout.shift(key, delta)
                    if (index + delta !in keys.indices) {
                        assertSame(layout, result)
                        continue
                    }
                    val expected = keys.toMutableList()
                    java.util.Collections.swap(expected, index, index + delta)
                    assertEquals(expected, result.row(row))
                    assertEquals(layout.row(1 - row), result.row(1 - row))
                    assertEquals(layout, result.shift(key, -delta))
                    assertStored(result)
                }
            }
        }
    }

    @Test fun capacityCountsEncodedTokensButAllowsMovingExistingKeysAtEverySplit() {
        val keys = QuickKeyLayout.supported.take(16)
        for (split in 0..16) {
            val full = QuickKeyLayout(keys.take(split), keys.drop(split))
            for (key in keys) {
                val moved = full.move(key, if (key in full.always) 1 else 0)
                assertEquals(16, moved.size)
                assertEquals(keys.toSet(), (moved.always + moved.expanded).toSet())
                assertEquals(split + if (key in full.always) -1 else 1, moved.always.size)
                assertStored(moved)
            }
            assertThrows(IllegalArgumentException::class.java) { full.move(QuickKeyLayout.supported.last(), 1) }
        }
    }

    @Test fun invalidEncodingsAndInvalidEditsAreRejected() {
        for (source in listOf("Esc :: :: Tab", "Esc :: Enter", "Esc ".repeat(17))) {
            assertThrows(source, IllegalArgumentException::class.java) { QuickKeyLayout.parse(source) }
        }
        assertThrows(IllegalArgumentException::class.java) { QuickKeyLayout(listOf("Esc"), listOf("Esc")) }
        val empty = QuickKeyLayout.parse("::")
        for (bad in listOf(-2, 0, 2)) {
            assertThrows(IllegalArgumentException::class.java) { empty.shift("Esc", bad) }
        }
        assertThrows(IllegalArgumentException::class.java) { empty.move("Esc", 2) }
        assertThrows(IllegalArgumentException::class.java) { empty.move("Enter", 0) }
    }
}
