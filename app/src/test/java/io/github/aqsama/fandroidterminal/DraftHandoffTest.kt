// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.linux.ReadOnlyGuestFiles
import org.junit.Assert.*
import org.junit.Test

class DraftHandoffTest {
    private fun draft() = EditorDraft().apply {
        startEditor("/root/app/main.kt", "/root/app/main.kt", "first\nval port = 123\nlast\n")
        text = "first\nval port = 9443\nlast\n"
    }

    @Test fun oneChangedLineIsIsolatedAndBoundToItsEditor() {
        val draft = draft()
        val transfer = requireNotNull(DraftHandoff.offer(draft))
        assertEquals("val port = 9443", transfer.replacement)
        assertEquals(2, transfer.start)
        assertEquals(1, transfer.removed)
        assertFalse(transfer.toString().contains("port"))
        assertTrue(transfer.matches(draft))
        draft.text += "more"
        assertFalse(transfer.matches(draft))
        val second = draft()
        assertFalse(transfer.matches(second))
        second.files.conflict = true
        assertNull(DraftHandoff.offer(second))
        second.files.conflict = false
        second.files.canonical = "/another.kt"
        assertNull(DraftHandoff.offer(second))
        second.files.canonical = second.path
        second.files.running = "Save"
        assertNull(DraftHandoff.offer(second))
    }

    @Test fun redirectHiddenAndUnrelatedLinesCannotBePreparedForCopy() {
        val draft = draft()
        for (text in listOf("first\n\u202eopt\nlast\n", "first\n\u200fopt\nlast\n",
            "first\nline\u2028break\nlast\n", "first\nbad\udb40\udc01name\nlast\n",
            "first\nstop\u001b\nlast\n", "first\n\nlast\n", "first\n" + "a".repeat(1025) + "\nlast\n",
            "outside\nval port = 123\nvar changed\n", "first\nlast\n")) {
            draft.text = text
            assertNull(requireNotNull(DraftHandoff.offer(draft)).replacement)
        }
        draft.path = "/root/../alias"
        draft.files.canonical = draft.path
        assertNull(DraftHandoff.offer(draft))
        draft.startEditor("/root/big", "/root/big", "x".repeat(ReadOnlyGuestFiles.TEXT_LIMIT + 1))
        draft.text = "small"
        assertNull(DraftHandoff.offer(draft))
    }

    @Test fun userEditsCannotBecomeLauncherArguments() {
        val draft = draft()
        draft.text = "first\nnew line\nsecond line\nlast\n"
        val transfer = requireNotNull(DraftHandoff.offer(draft))
        assertEquals("new line\nsecond line", transfer.replacement)
        for (editor in LiveGuestEditor.entries) {
            val args = editor.launcher("92056277-9755-42bb-9f9c-1b5371708dd2", "Edit", transfer.path).arguments
            assertEquals(draft.path, args.last())
            assertTrue(args.none { it.contains("new line") || it.contains("port") })
        }
    }

    @Test fun packageSuccessCanOnlyReopenTheOriginalTaskInItsOriginalGuest() {
        val book = RunbookState()
        val route = Screen.Packages("d1", "git")
        val task = BookCell("Repository status", STATUS_CELL, guest = "d1")
        book.record("failed", task)
        val point = GitInstallReturn(route, "service", book.editorTicket, "failed", task)
        assertTrue(point.matches(route, "service", book))
        assertFalse(point.matches(route.copy(), "service", book))
        assertFalse(point.matches(Screen.Packages("d2", "git"), "service", book))
        assertFalse(point.matches(route, "new service", book))
        book.retain(emptySet())
        assertTrue(point.matches(route, "service", book))
        book.edit(task.copy(command = "pwd"))
        assertFalse(point.matches(route, "service", book))
        book.load(task)
        assertFalse(point.matches(route, "service", book))
    }
}
