// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class DraftRecoveryTest {
    private var stored: RecoveryText? = null
    private var reads = 0
    private var fail = false
    private var saved = 0
    private var cleared = 0

    private fun editor(scope: CoroutineScope): EditorDraft {
        val draft = EditorDraft()
        draft.recovery = DraftRecovery(scope, { stored != null }, {
            reads++
            if (fail) error("Unreadable record")
            stored
        }, {
            if (fail) error("Storage unavailable")
            saved++
            stored = it
        }, {
            if (fail) error("Delete failed")
            cleared++
            stored = null
        }, Dispatchers.Unconfined)
        draft.recovery!!.inspect()
        return draft
    }

    @Test fun noAutomaticPersistenceOrRebindingToANewEditor() = runBlocking(Dispatchers.Unconfined) {
        val draft = editor(this)
        yield() // Let the asynchronous probe reach Absent before opting in.
        val store = draft.recovery!!
        draft.startEditor("/root/a", "/root/a", "start")
        val stale = draft.files.editorIdentity
        draft.text = "some edits"
        store.changed(draft, debounce = false)
        assertNull(stored)
        draft.startEditor("/root/b", "/root/b", "new")
        draft.text = "more"
        store.allow(draft, stale)
        assertNull(stored)
        store.allow(draft, draft.files.editorIdentity)
        yield()
        assertEquals(RecoveryText("/root/b", "new", "more"), stored)
        assertEquals(RecoveryPhase.Saved, store.phase)
        draft.text = "pending write"
        store.changed(draft)
        store.forget()
        yield()
        assertNull(stored)
        assertEquals(1, cleared)
    }

    @Test fun probingDoesNotReadContentsAndResumeRestoresOriginalForConflictCheck() = runBlocking(Dispatchers.Unconfined) {
        stored = RecoveryText("/root/note", "line\r\n", "edited")
        val draft = editor(this)
        yield()
        val vault = draft.recovery!!
        assertEquals(RecoveryPhase.Found, vault.phase)
        assertEquals(0, reads)
        assertTrue(vault.protectsGuest)
        vault.open()
        yield()
        assertNull(draft.path)
        vault.restore(draft)
        assertEquals("/root/note", draft.files.canonical)
        assertEquals("line\r\n", draft.baseline)
        assertTrue(draft.dirty)
        assertEquals("edited", draft.text)
        assertEquals(0, saved)
    }

    @Test fun recoveryRetryKeepsTheGuardEvenWhenTheTimestampCannotBeRead() = runBlocking(Dispatchers.Unconfined) {
        val record = RecoveryText("/root/a", "old", "local")
        var readable = false
        var calls = 0
        val recovery = DraftRecovery(this, { true }, { check(readable); record },
            { error("never write") }, { error("never clear") }, Dispatchers.Unconfined,
            modified = { check(++calls == 1); 1797451200000L })
        recovery.inspect()
        yield()
        assertEquals(0, calls)
        recovery.open()
        yield()
        assertEquals(RecoveryPhase.Unreadable, recovery.phase)
        assertEquals(1797451200000L, recovery.modifiedAt)
        assertNull(recovery.offered)
        recovery.open()
        yield()
        assertNull(recovery.modifiedAt)
        assertEquals(RecoveryPhase.Unreadable, recovery.phase)
        assertTrue(recovery.protectsGuest)
        readable = true
        recovery.open()
        yield()
        assertEquals(RecoveryPhase.Available, recovery.phase)
        assertEquals(record, recovery.offered)
        assertNull(recovery.modifiedAt)
        assertEquals(2, calls)
    }

    @Test fun anUnreadableCopySurvivesAndDiscardMustSucceed() = runBlocking(Dispatchers.Unconfined) {
        stored = RecoveryText("/file", "saved", "modified")
        fail = true
        val draft = editor(this)
        yield()
        val recovery = draft.recovery!!
        recovery.open()
        yield()
        assertEquals(RecoveryPhase.Unreadable, recovery.phase)
        recovery.forget()
        yield()
        assertEquals(RecoveryPhase.RemoveFailed, recovery.phase)
        assertNotNull(stored)
        fail = false
        recovery.forget()
        yield()
        assertFalse(recovery.protectsGuest)
        assertNull(stored)
    }

    @Test fun saveFailureNeverDisplaysSavedAndRetryUsesLatestText() = runBlocking(Dispatchers.Unconfined) {
        val draft = editor(this)
        yield()
        draft.startEditor("/file", "/file", "saved")
        val recovery = draft.recovery!!
        draft.text = "new"
        fail = true
        recovery.allow(draft, draft.files.editorIdentity)
        yield()
        assertEquals(RecoveryPhase.WriteFailed, recovery.phase)
        fail = false
        draft.text = "newer"
        recovery.changed(draft, debounce = false)
        yield()
        assertEquals("newer", stored?.edited)
        draft.text = "saved"
        recovery.changed(draft)
        yield()
        assertNull(stored)
    }

    @Test fun stoppingAfterFailedUpdateClearsOldCopyButKeepsCurrentEdits() = runBlocking(Dispatchers.Unconfined) {
        val draft = editor(this)
        yield()
        val recovery = draft.recovery!!
        draft.startEditor("/file", "/file", "original")
        draft.text = "old edits"
        recovery.allow(draft, draft.files.editorIdentity)
        yield()
        fail = true
        draft.text = "current edits"
        recovery.changed(draft, debounce = false)
        yield()
        assertEquals(RecoveryPhase.WriteFailed, recovery.phase)
        assertEquals("old edits", stored?.edited)

        fail = false
        recovery.forget()
        yield()
        assertNull(stored)
        assertEquals(RecoveryPhase.Absent, recovery.phase)
        assertEquals("current edits", draft.text)
        assertTrue(draft.dirty)
        recovery.changed(draft, debounce = false)
        assertNull(stored)
    }

    @Test fun backgroundFlushPersistsOnlyLatestAuthorizedEditAndNeverRecreatesDiscardedCopy() =
        runBlocking(Dispatchers.Unconfined) {
            val draft = editor(this)
            yield()
            val recovery = draft.recovery!!
            draft.startEditor("/file", "/file", "original")
            draft.text = "private edit"
            recovery.changed(draft)
            recovery.flush()
            assertNull(stored)

            recovery.allow(draft, draft.files.editorIdentity)
            yield()
            draft.text = "more"
            recovery.changed(draft)
            draft.text = "latest"
            recovery.changed(draft)
            assertEquals("private edit", stored?.edited)
            recovery.flush()
            yield()
            assertEquals("latest", stored?.edited)
            assertEquals(RecoveryPhase.Saved, recovery.phase)
            assertEquals(2, saved)

            draft.text = "not kept"
            recovery.changed(draft)
            recovery.forget()
            recovery.flush()
            yield()
            assertNull(stored)
            assertEquals(RecoveryPhase.Absent, recovery.phase)
        }
}
