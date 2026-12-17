// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import org.junit.Assert.*
import org.junit.Test

class ProjectWorkTest {
    private val work = BookCell("Status", STATUS_CELL, guest = "job", directory = "/root/a")
    private fun entry(id: String, cell: BookCell = work, running: Boolean = false, code: Int? = 0) =
        BookResult(id, cell, "done", "", running, !running && code == 0, false, exitCode = code)

    @Test fun recentlyOpenedFoldersCannotRevealOtherTasksAndJobsAppearFirst() {
        val other = work.copy(directory = "/root/b")
        val page = BookPage(work, "Work", result = entry("a"), previous = listOf(
            entry("a"), entry("b"), entry("c", other), entry("d", work.copy(guest = null, directory = null)),
            entry("e", work.copy(guest = "other")), entry("f", running = true), entry("f"), entry("g"), entry("h"),
        ))
        assertEquals(listOf("f", "b", "g"), page.projectRuns().map { it.session })
    }

    @Test fun onlyTheCurrentBuiltInCanSuppressGitSuggestions() {
        val page = BookPage(work, "Work")
        for (code in listOf(127, 128)) {
            assertTrue(page.copy(result = entry("a", code = code)).repositoryUnavailable())
            assertFalse(page.copy(result = entry("a", code = code), edits = true).repositoryUnavailable())
            assertFalse(page.copy(result = entry("a", work.copy(directory = "/root/b"), code = code)).repositoryUnavailable())
            assertFalse(page.copy(result = entry("a", work.copy(command = "custom"), code = code)).repositoryUnavailable())
        }
        assertFalse(page.copy(result = entry("a", code = 0)).repositoryUnavailable())
    }
}
