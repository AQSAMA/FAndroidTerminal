// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.linux.ReadOnlyGuestFiles
import org.junit.Assert.*
import org.junit.Test

class ReadBackTest {
    private fun newDraft() = EditorDraft().apply {
        startEditor("/root/app/config", "/root/app/config", "port=8080\r\n")
        text = "port=9090\r\n"
    }

    @Test fun reportsExactMatchesOrUnverifiedWithoutChangingEditor() {
        val draft = newDraft()
        val check = requireNotNull(ReadBackDraft.offer(draft))
        fun observe(text: String) = check.classify(ReadOnlyGuestFiles.Text(text))
        assertEquals(ReadBackOutcome.MatchesDraft, observe(draft.text))
        assertEquals(ReadBackOutcome.MatchesOriginal, observe(draft.baseline))
        assertEquals(ReadBackOutcome.Differs, observe("port=9090\n"))
        assertEquals(ReadBackOutcome.Differs, observe("port=9999\r\n"))
        assertEquals(ReadBackOutcome.Unverified, check.classify(null))
        assertEquals(ReadBackOutcome.Unverified, check.classify(ReadOnlyGuestFiles.Directory(emptyList())))
        assertEquals("port=8080\r\n", draft.baseline)
        assertEquals("port=9090\r\n", draft.text)
        assertTrue(draft.dirty)
        assertFalse(draft.files.conflict)
        assertNull(draft.files.review)
    }

    @Test fun invalidatesOnAnyDraftOrModalChangeIncludingReopeningIdenticalFile() {
        val draft = newDraft()
        val check = requireNotNull(ReadBackDraft.offer(draft))
        assertTrue(check.matches(draft))
        assertFalse(check.matches(newDraft()))
        draft.files.details = draft.path
        assertFalse(check.matches(draft))
        draft.files.details = null
        draft.files.running = "Save"
        assertFalse(check.matches(draft))
        draft.files.running = null
        draft.baseline = "other original"
        assertFalse(check.matches(draft))
        draft.baseline = "port=8080\r\n"
        draft.text = "later edit"
        assertFalse(check.matches(draft))
        draft.startEditor("/root/app/config", "/root/app/config", "port=8080\r\n")
        draft.text = "port=9090\r\n"
        assertFalse(check.matches(draft))
    }

    @Test fun refusesCleanDraftsAndUnconfinedOrAliasedPaths() {
        val draft = newDraft()
        draft.text = draft.baseline
        assertNull(ReadBackDraft.offer(draft))
        for (path in listOf("/shared/config", "/proc/config", "/root/../config", "/root/a//config", "/root/a\nconfig")) {
            draft.startEditor(path, path, "original")
            draft.text = "edited"
            assertNull(path, ReadBackDraft.offer(draft))
        }
        draft.startEditor("/root/link", "/root/real", "original")
        draft.text = "edited"
        assertNull(ReadBackDraft.offer(draft))
    }
}
