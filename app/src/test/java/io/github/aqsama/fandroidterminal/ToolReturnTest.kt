// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import org.junit.Assert.*
import org.junit.Test

class ToolReturnTest {
    @Test fun destinationsCannotMoveEditsAcrossGuests() {
        assertNull(ToolReturn.from(Screen.Files("one"), "two"))
        assertNull(ToolReturn.from(Screen.Environment("one"), "two"))
        assertNull(ToolReturn.from(Screen.Terminal, "one"))
        assertNull(ToolReturn.from(Screen.Environments, null))
        assertEquals(Screen.Files("one"), ToolReturn.from(Screen.Files("one"), "one")?.screen)
    }

    @Test fun returningFromACombinedPackageCatalogKeepsOnlyTheReviewedTarget() {
        val target = ToolReturn.from(Screen.Packages(null, "git"), "two")
        assertEquals(Screen.Packages("two", "git"), target?.screen)
    }

    @Test fun splitDraftSurvivesItsLastShellAndReturnsOnlyToItsOwnFiles() {
        val files = Screen.Files("original")
        val point = requireNotNull(ToolReturn.from(files, "original"))
        org.junit.Assert.assertEquals(files, point.afterReview(true, 0, Screen.Terminal))
        org.junit.Assert.assertNull(point.afterReview(true, 1, Screen.Terminal))
        org.junit.Assert.assertNull(point.afterReview(true, 0, Screen.Files("other")))
        org.junit.Assert.assertNull(point.afterReview(false, 0, Screen.Terminal))
        org.junit.Assert.assertNull(ToolReturn.from(Screen.Packages("other"), "other")?.afterReview(true, 0, Screen.Terminal))
    }
}
