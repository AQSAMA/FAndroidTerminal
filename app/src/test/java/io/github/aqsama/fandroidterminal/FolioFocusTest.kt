// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FolioFocusTest {
    @Test fun sparseDirectoryReturnsSpaceToTheTerminal() {
        fun directory(sessions: Int, archive: Boolean = false, scale: Float = 1f) =
            folioPaneHeight(840.dp, scale, sessions, archive, expanded = false, editing = false)

        assertTrue(directory(1) < directory(3))
        assertTrue(directory(3) < directory(3, archive = true))
        assertTrue(directory(3) < directory(3, scale = 1.4f))
        assertTrue(directory(12, scale = 2f) < 500.dp)
    }

    @Test fun resizingWorksForBothPanesIncludingInShortWindows() {
        for (height in listOf(320.dp, 480.dp, 640.dp, 891.dp)) {
            for (rows in listOf(null, 1, 12)) {
                val normal = folioPaneHeight(height, 1f, rows, false, expanded = false, editing = false)
                val expanded = folioPaneHeight(height, 1f, rows, false, expanded = true, editing = false)
                assertTrue(normal < expanded)
                assertTrue(height - normal >= height * .4f)
                assertTrue(height - expanded >= 96.dp)
            }
        }
    }

    @Test fun browserInputPrioritizesSearchButKeepsTheTerminalReturnControl() {
        val height = 324.dp
        val editing = folioPaneHeight(height, 1f, 1, false, expanded = false, editing = true)
        assertTrue(editing > folioPaneHeight(height, 1f, 1, false, expanded = true, editing = false))
        assertTrue(height - editing >= 48.dp)
        assertEquals(editing, folioPaneHeight(height, 1f, null, true, expanded = true, editing = true))
        assertEquals(0.dp, folioPaneHeight(40.dp, 1f, null, false, expanded = true, editing = true))
    }
}
