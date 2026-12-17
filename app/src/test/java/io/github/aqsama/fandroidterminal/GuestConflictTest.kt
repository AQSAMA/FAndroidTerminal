// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.linux.GuestFiles
import java.nio.file.Files
import java.nio.file.Paths
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GuestConflictTest {
    @get:Rule val temp = TemporaryFolder()
    private val draft = EditorDraft().apply {
        startEditor("/file", "/file", "first")
        text = "edited 😄\r\n"
        files.offset = 2
    }

    @Test fun reloadOnlyDiscardsAfterReviewAndMatchingSecondRead() {
        val guest = GuestFiles(temp.root)
        val file = temp.newFile("file").apply { writeText("second") }
        val source = DraftSnapshot(draft)
        fun read() = DraftReview(source, guest.readDraft(source.path, source.canonical))
        assertFalse(source.finishRead(draft, read(), false, null))
        val shown = requireNotNull(draft.files.review)
        assertTrue(draft.files.conflict)
        assertEquals("second", shown.latest.text)
        assertEquals("first", shown.original.text)
        assertEquals("edited 😄\r\n", shown.local.text)
        file.writeText("third")
        assertFalse(source.finishRead(draft, read(), true, shown))
        assertEquals("edited 😄\r\n", draft.text)
        assertEquals(2, draft.files.offset)
        assertTrue(draft.dirty)
        val updated = draft.files.review
        assertEquals("third", updated?.latest?.text)
        assertFalse(source.finishRead(draft, read(), true, shown))
        assertTrue(source.finishRead(draft, read(), true, updated))
        assertEquals("third", draft.text)
        assertFalse(draft.dirty)
        assertNull(draft.files.review)
        assertFalse(draft.files.conflict)
        assertEquals("third", file.readText())
    }

    @Test fun staleOrUnreviewedReloadCannotDiscardEditsEvenAtTheSamePath() {
        val source = DraftSnapshot(draft)
        val result = DraftReview(source, "new")
        assertFalse(source.finishRead(draft, result, true, null))
        assertTrue(draft.dirty)
        draft.text = "later"
        assertFalse(source.finishRead(draft, result, true, result))
        draft.startEditor("/file", "/file", "first")
        draft.text = source.local
        assertFalse(source.finishRead(draft, result, true, null))
        source.finishKeepBoth(draft, "/other", "/other")
        assertEquals("/file", draft.path)
        assertNull(draft.files.review)
        assertTrue(draft.dirty)
        assertFalse(result.toString().contains("edited"))
    }

    @Test fun keepBothSwitchesOnlyAfterSuccessfulCreationAndLeavesOriginalUntouched() {
        val guest = GuestFiles(temp.root)
        val file = temp.newFile("file").apply { writeText("external") }
        val source = DraftSnapshot(draft)
        draft.files.conflict = true
        temp.newFolder("notes")
        val other = temp.newFile("occupied").apply { writeText("mine") }
        Files.createSymbolicLink(temp.root.toPath().resolve("dangling"), Paths.get("missing"))
        fun save(path: String) = guest.saveDraftCopy(path, source.path, source.canonical, source.local)
        for (path in listOf("/occupied", "/dangling", "/file", "/notes/../file")) {
            assertThrows(GuestFileChanged::class.java) { save(path) }
        }
        assertEquals("mine", other.readText())
        assertFalse(temp.root.resolve("missing").exists())
        assertTrue(draft.dirty)
        val copy = "/notes/copy"
        source.finishKeepBoth(draft, copy, save(copy))
        assertEquals("external", file.readText())
        assertEquals(source.local, guest.read(copy))
        assertEquals(copy, draft.path)
        assertEquals(copy, draft.files.canonical)
        assertEquals("/notes", draft.directory)
        assertFalse(draft.dirty)
        assertFalse(draft.files.conflict)
        guest.saveDraft(copy, draft.files.canonical, draft.baseline, "next")
        assertEquals("next", guest.read(copy))
        assertEquals("external", file.readText())
    }

    @Test fun aDeletedOriginalCannotBeRecreatedViaAliasByKeepBoth() {
        val guest = GuestFiles(temp.root)
        temp.newFolder("notes")
        assertThrows(GuestFileChanged::class.java) {
            guest.saveDraftCopy("/notes/../file", "/file", "/file", "edits")
        }
        assertFalse(temp.root.resolve("file").exists())
        guest.saveDraftCopy("/rescue", "/file", "/file", "edits")
        assertEquals("edits", guest.read("/rescue"))
    }

    @Test fun boundedComparisonStartsAtFirstChangeAndPreservesNewlinesAndScalars() {
        val prefix = "a".repeat(767) + "😀" + "\r\n".repeat(5000)
        draft.baseline = prefix + "base"
        draft.text = prefix + "local\n"
        val review = DraftReview(draft, prefix + "file")
        assertTrue(review.page > 0)
        assertEquals(listOf(review.page), review.differences)
        for (version in listOf(review.local, review.latest, review.original)) {
            assertEquals(version.text, version.pages.joinToString("") { it.slice(version.text) })
            assertTrue(version.pages.all { it.end - it.start <= 769 })
            assertFalse(version.pages.any { it.slice(version.text).last().isHighSurrogate() || it.slice(version.text).endsWith('\r') })
        }
        assertNull(review.local.part(review.count))
    }
}
