// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.linux.GuestFiles
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DraftMergeTest {
    @get:Rule val temp = TemporaryFolder()
    private val base = "[app]\nport=8080\nlevel=info\n"
    private val local = "[app]\nport=8081\nlevel=debug\n"
    private val linux = "[app]\nport=9090\nlevel=info\n"
    private val result = "[app]\nport=9090\nlevel=debug\n"

    private fun editor() = EditorDraft().apply {
        startEditor("/config", "/config", base)
        text = local
        files.offset = 3
        files.conflict = true
        files.review = DraftReview(this, linux)
    }

    private fun DraftReview.propose(side: DraftSide = DraftSide.Linux): DraftMergePreview {
        val merge = requireNotNull(merge)
        merge.begin()
        merge.choose(side)
        merge.advance()
        return requireNotNull(merge.preview)
    }

    @Test fun disjointChangesAndMatchingEditsPreserveEmptyLinesScalarsAndEndings() {
        for (separator in listOf("\n", "\r\n")) for (tail in listOf("", separator)) {
            fun text(a: String, b: String, c: String) = listOf("", a, "", b, c).joinToString(separator) + tail
            val merge = requireNotNull(DraftMerge.create(text("one", "two", "three"),
                text("أهلاً", "two", "😄"), text("one", "2", "😄")))
            assertNull(merge.preview)
            assertTrue(merge.conflicts.isEmpty())
            merge.begin()
            val preview = requireNotNull(merge.preview)
            assertEquals(text("أهلاً", "2", "😄"), preview.text)
            assertEquals("أهلاً", preview.text.substring(preview.changes.single()))
            assertFalse(preview.toString().contains("أهلاً"))
        }
    }

    @Test fun everyConflictRequiresAnExplicitChoiceAndAnyRevisionInvalidatesThePreview() {
        val merge = requireNotNull(DraftMerge.create("a\nb\nc", "aa\nb\ncc", "a2\nb2\nc2"))
        merge.begin()
        merge.advance()
        assertEquals(1, merge.current?.number)
        assertNull(merge.selected)
        merge.choose(DraftSide.Local)
        merge.advance()
        assertEquals(3, merge.current?.number)
        merge.advance()
        assertNull(merge.preview)
        merge.choose(DraftSide.Linux)
        merge.advance()
        assertEquals("aa\nb2\nc2", merge.preview?.text)
        merge.back()
        assertNull(merge.preview)
        assertEquals(DraftSide.Linux, merge.selected)
        merge.choose(DraftSide.Local)
        merge.advance()
        assertEquals("aa\nb2\ncc", merge.preview?.text)
        merge.cancel()
        assertNull(merge.preview)
        merge.begin()
        assertNull(merge.selected)
    }

    @Test fun ambiguousOrUnsafeInputsRemainCompareOnly() {
        for (unsafe in listOf("a\nnew\nb\nc", "a\nc", "b\na\nc", "a\nc\nd", "a\na\nc",
            "a\n\nc", "a\nb \nc", "a\r\nx\nc", "a\r\nx\r\nc", "a\nx\nc\n", "a\nx\u0000\nc", "a\nx\uD800\nc",
            "a\n\u202Ecode\nc", "a\nx\u2028\nc", "a\nx\uDB40\uDC41\nc", "x".repeat(4097))) {
            assertNull(DraftMerge.create("a\nb\nc", unsafe, "a\nb\nz"))
        }
        val repeated = "a\nb\nb"
        assertNull(DraftMerge.create(repeated, "a\nx\nb", "y\nb\nb"))
        assertNull(DraftMerge.create("a", "a", "b"))
        assertNull(DraftMerge.create("a", "b", "b"))
        val long = (1..97).joinToString("\n")
        assertNull(DraftMerge.create(long, "a$long", "b$long"))
        fun wide(odd: Boolean?) = (1..24).joinToString("\n") { i ->
            i.toString() + if ((i % 2 == 1) == odd) "x".repeat(182) else ""
        }
        assertNull(DraftMerge.create(wide(null), wide(true), wide(false)))
    }

    @Test fun useIsAnEditorOnlyRebaseAndASubsequentDiskChangeStillBlocksNormalSave() {
        val guest = GuestFiles(temp.root)
        val file = temp.newFile("config").apply { writeText(linux) }
        val draft = editor()
        val review = requireNotNull(draft.files.review)
        val preview = review.propose()
        assertEquals(local, draft.text)
        assertEquals(base, draft.baseline)
        assertTrue(review.useMerge(draft, preview))
        assertNull(draft.files.review)
        assertTrue(draft.dirty)
        assertFalse(draft.files.conflict)
        assertEquals(result, draft.text)
        assertEquals(linux, draft.baseline)
        assertEquals(linux, file.readText())
        fun save() = guest.saveDraft("/config", draft.files.canonical, draft.baseline, draft.text)
        file.writeText("another edit")
        assertThrows(GuestFileChanged::class.java) { save() }
        assertEquals("another edit", file.readText())
        file.writeText(linux)
        save()
        assertEquals(result, file.readText())
    }

    @Test fun staleForeignOrDismissedPreviewAndBusyEditorsDoNotReplaceTheDraft() {
        val draft = editor()
        val review = requireNotNull(draft.files.review)
        val proposed = review.propose()
        assertFalse(review.useMerge(draft, requireNotNull(editor().files.review).propose()))
        review.merge!!.back()
        assertFalse(review.useMerge(draft, proposed))
        val current = review.propose()
        assertFalse(review.useMerge(draft, proposed))
        draft.files.running = "Reading"
        assertFalse(review.useMerge(draft, current))
        draft.files.running = null
        draft.files.problem = "File unavailable"
        assertFalse(review.useMerge(draft, current))
        draft.files.problem = null
        draft.baseline = "different"
        assertFalse(review.useMerge(draft, current))
        draft.baseline = base
        draft.text = "new edits"
        assertFalse(review.useMerge(draft, current))
        draft.text = local
        draft.files.review = DraftReview(draft, "changed again")
        assertFalse(review.useMerge(draft, current))
        draft.startEditor("/config", "/config", base)
        draft.text = local
        draft.files.review = review
        draft.files.conflict = true
        assertFalse(review.useMerge(draft, current))
        assertEquals(local, draft.text)
        assertEquals(base, draft.baseline)
    }

    @Test fun choosingOnlyLinuxCannotSilentlyDiscardTheDraft() {
        val draft = editor()
        draft.text = local.replace("debug", "info")
        val review = DraftReview(draft, linux)
        draft.files.review = review
        val preview = review.propose()
        assertEquals(linux, preview.text)
        assertTrue(preview.changes.isEmpty())
        assertFalse(review.useMerge(draft, preview))
        assertTrue(draft.dirty)
        assertSame(review, draft.files.review)
    }

    @Test fun undoRestoresUnchosenContentAndCannotOverwriteLaterEditsOrReopenedFiles() {
        fun apply(draft: EditorDraft): DraftMergeUndo {
            val review = requireNotNull(draft.files.review)
            assertTrue(review.useMerge(draft, review.propose()))
            return requireNotNull(draft.files.mergeUndo)
        }
        val draft = editor()
        val undo = apply(draft)
        assertTrue(undo.restore(draft))
        assertEquals(local, draft.text)
        assertEquals(base, draft.baseline)
        assertEquals(3, draft.files.offset)
        assertTrue(draft.files.conflict)
        assertFalse(undo.restore(draft))
        val next = editor()
        val stale = apply(next)
        next.text = "new edits"
        assertFalse(stale.restore(next))
        next.startEditor("/config", "/config", linux)
        next.text = result
        assertFalse(stale.restore(next))
        assertEquals(result, next.text)
    }

    @Test fun onlyExistingRecoveryOptInFollowsTheRebaseAndUndo() = runBlocking(Dispatchers.Unconfined) {
        for (optIn in listOf(false, true)) {
            var stored: RecoveryText? = null
            val draft = editor()
            val recovery = DraftRecovery(this, { false }, { stored }, { stored = it }, { stored = null },
                Dispatchers.Unconfined)
            draft.recovery = recovery
            recovery.inspect()
            yield()
            if (optIn) recovery.allow(draft, draft.files.editorIdentity)
            val review = requireNotNull(draft.files.review)
            assertTrue(review.useMerge(draft, review.propose()))
            recovery.flush()
            yield()
            assertEquals(if (optIn) RecoveryText("/config", linux, result) else null, stored)
            assertTrue(draft.files.mergeUndo!!.restore(draft))
            recovery.flush()
            yield()
            assertEquals(if (optIn) RecoveryText("/config", base, local) else null, stored)
        }
    }
}
