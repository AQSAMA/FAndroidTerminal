// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrimitivesTest {
    @Test fun oversizedPasteBlocksThePreviousCopyUntilTheNextSuccessfulEdit() {
        val copy = SavedCommandCopy("pwd")
        copy.edit("x".repeat(16_385))
        assertEquals("pwd", copy.text)
        assertEquals(R.string.saved_commands_size_limit, copy.error)
        assertNull(copy.forReview("pwd"))

        val atLimit = "x".repeat(16_384)
        copy.edit(atLimit)
        assertNull(copy.error)
        assertNull(copy.forReview("pwd"))
        assertEquals(atLimit, copy.forReview(atLimit))
    }

    @Test fun invalidImportsAndEditsStayEditableButAreNotReviewable() {
        val imported = "echo\u202etext"
        val copy = SavedCommandCopy(imported)
        assertEquals(imported, copy.text)
        assertNull(copy.forReview(imported))
        for (invalid in listOf("pwd\nwhoami", "echo\tbad", "  ")) {
            copy.edit(invalid)
            assertEquals(invalid, copy.text)
            assertNull(copy.forReview(invalid))
        }
        val corrected = "  printf 'مرحبا'  "
        copy.edit(corrected)
        assertEquals(corrected, copy.forReview(corrected))
    }

    @Test fun filteringPreservesDuplicateSourcePositionsAndCommandWhitespace() {
        val commands = listOf("", "pwd", "  ", "printf 'مرحبا'", "pwd", "git  status")
        assertEquals(listOf(1, 3, 4, 5), savedCommandMatches(commands, " "))
        assertEquals(listOf(1, 4), savedCommandMatches(commands, " PWD "))
        assertEquals(listOf(3), savedCommandMatches(commands, "مرحبا"))
        assertTrue(savedCommandMatches(commands, "git status").isEmpty())
    }

    @Test fun keepsContextInkWhenReadableAndFallsBackAcrossIntermediateTones() {
        val pale = Color(0xFFD7A8BB)
        val deep = Color(0xFF9D2453)
        assertEquals(pale, Color.Black.readableInk(pale, deep))
        assertEquals(deep, Color.White.readableInk(pale, deep))
        for (index in 0..255) {
            val level = index / 255f
            val surface = Color(level, level, level, 1f)
            val base = surface.luminance() + .05f
            for (ink in listOf(surface.readableInk(), surface.readableInk(pale, deep))) {
                val text = ink.luminance() + .05f
                assertTrue("gray $index: $ink", maxOf(base, text) / minOf(base, text) >= 4.5f)
            }
        }
    }
}
