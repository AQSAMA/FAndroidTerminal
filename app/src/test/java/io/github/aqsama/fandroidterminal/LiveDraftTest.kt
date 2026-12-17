// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.linux.GuestFiles
import io.github.aqsama.fandroidterminal.runtime.linux.ReadOnlyGuestFiles
import java.nio.file.Files
import java.nio.file.Paths
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LiveDraftTest {
    @get:Rule val temp = TemporaryFolder()
    private val file = LiveFilesLocation("guest", "service", "/work/notes", preview = true)
    private val draft = EditorDraft()
    private val state = draft.files

    private fun present(text: String, location: LiveFilesLocation = file): LiveDraft {
        state.openLive(location)
        return LiveDraft(draft, location, ReadOnlyGuestFiles.Text(text)).also { it.present() }
    }

    @Test fun exactPreviewBecomesAnInMemoryDraftNotANavigationOrLaunch() {
        val text = "أهلاً\r\n".repeat(200) + "a".repeat(8191) + "😀\r\n"
        val preview = present(text)
        state.publishLiveEditor(file, Any(), available = true)
        assertTrue(state.requestLiveEditor())
        assertNull(draft.path)
        assertTrue(preview.open())
        assertFalse(preview.open())
        assertEquals("/root", draft.directory)
        assertEquals(file.path, draft.path)
        assertEquals(file.path, state.canonical)
        assertEquals(text, draft.text)
        assertEquals(text, draft.baseline)
        assertFalse(draft.dirty)
        assertNull(state.liveEditorRequest)
        assertFalse(state.canRequestLiveEditor)
        assertNull(state.running)
        draft.clear()
        assertNull(draft.path)
        assertEquals("", draft.text)
        assertEquals("", draft.baseline)
        assertFalse(preview.open())
    }

    @Test fun returningToFilesReusesTheSameGuestDraftButANewWorkspaceDoesNot() {
        val workspace = WorkspaceState()
        val first = workspace.draft(file.guest)
        first.files.openLive(file)
        val preview = LiveDraft(first, file, ReadOnlyGuestFiles.Text(""))
        preview.present()
        assertTrue(preview.open()) // No live terminal-editor proof is required.
        first.text = "in memory"
        first.files.offset = 4
        preview.dismiss()
        assertNull(workspace.draft("other").path)
        assertTrue(workspace.hasDirtyDraft(file.guest))
        assertEquals("in memory", workspace.draft(file.guest).text)
        assertEquals(4, workspace.draft(file.guest).files.offset)
        assertNull(WorkspaceState().draft(file.guest).path)
    }

    @Test fun refreshDisposalAndEvenSamePathReentryInvalidateOldActions() {
        val old = present("old")
        val next = present("fresh")
        assertFalse(old.open())
        old.dismiss()
        state.openLive(file.copy(path = "/work", preview = false))
        state.openLive(file)
        assertFalse(next.open())
        val stale = present("stale")
        stale.dismiss()
        assertFalse(stale.open())
        val current = present("current")
        stale.dismiss()
        assertTrue(current.open())
        assertEquals("current", draft.text)
    }

    @Test fun aDirectoryWrongGuestAndOldServiceCannotSupplyDraftText() {
        state.openLive(file)
        for (location in listOf(file.copy(preview = false), file.copy(guest = "another"), file.copy(generation = "old"))) {
            val wrong = LiveDraft(draft, location, ReadOnlyGuestFiles.Text("not this preview"))
            wrong.present()
            assertFalse(wrong.open())
        }
        assertNull(draft.path)
        assertFalse(present("not a file", file.copy(preview = false)).open())
    }

    @Test fun browsingCannotOverwriteEvenACleanOpenEditorOrPendingPicker() {
        state.picker = FilePicker("guest", "service", 1, "/work")
        assertFalse(present("waiting").open())
        state.picker = null
        state.running = "Opening"
        assertFalse(present("busy").open())
        state.running = null
        assertTrue(present("original").open())
        assertFalse(present("fresh").open())
        draft.text = "unsaved"
        state.browsingLiveWithDraft = true
        state.page = 1
        state.offset = 8
        assertFalse(present("other", file.copy(path = "/other")).open())
        assertFalse(present("another version").open())
        assertEquals("original", draft.baseline)
        assertEquals("unsaved", draft.text)
        assertEquals(file.path, draft.path)
        assertEquals(1, state.page)
        assertEquals(8, state.offset)
        assertTrue(state.browsingLiveWithDraft)
    }

    @Test fun androidCopyCanClaimOnlyTheCurrentRenderedSnapshotOnce() {
        val original = "guest text\r\n"
        assertTrue(present(original).open())
        draft.text = "edited 🦉\r\n"
        val source = LiveDraftCopySource(state.editorIdentity, file.path, draft.text)
        val picker = FilePicker(file.guest, file.generation, 1, file.path)
        val canceled = LiveDraftAndroidCopy(picker, source)
        val active = LiveDraftAndroidCopy(picker, source)
        state.androidCopy = active
        assertFalse(canceled.claim(draft))
        assertTrue(active.claim(draft))
        assertFalse(active.claim(draft))
        assertEquals("edited 🦉\r\n", active.source.text)
        assertEquals(original, draft.baseline)
        assertTrue(draft.dirty)
    }

    @Test fun changedOrReplacedDraftInvalidatesAndroidCopyEvenAtSamePath() {
        assertTrue(present("base").open())
        draft.text = "first edit"
        val picker = FilePicker(file.guest, file.generation, 1, file.path)
        val source = LiveDraftCopySource(state.editorIdentity, file.path, draft.text)
        val pending = LiveDraftAndroidCopy(picker, source)
        state.androidCopy = pending
        draft.text = "further edits"
        assertFalse(pending.claim(draft))
        assertEquals("further edits", draft.text)
        // Even the same path and byte sequence represent a different editor now.
        draft.startEditor(file.path, file.path, source.text)
        assertNull(state.androidCopy)
        assertFalse(source.matches(draft))
        assertFalse(pending.claim(draft))
    }

    @Test fun idleSaveRechecksPreviewAndExplicitReloadRefusesAliasSubstitution() {
        val guest = GuestFiles(temp.root)
        val folder = temp.newFolder("work")
        val original = folder.resolve("notes").apply { writeText("first\r\n") }
        assertTrue(present("first\r\n").open())
        fun save() = guest.saveDraft(file.path, state.canonical, draft.baseline, draft.text)
        draft.text = "saved"
        assertEquals("first\r\n", original.readText())
        save()
        assertEquals("saved", original.readText())
        draft.baseline = draft.text
        draft.text = "my edit"
        original.writeText("terminal edit")
        assertThrows(GuestFileChanged::class.java) { save() }
        assertEquals("terminal edit", original.readText())
        assertEquals("terminal edit", guest.readDraft(file.path, state.canonical))
        guest.putFile("/work/copy", draft.text.byteInputStream())
        assertEquals("my edit", guest.read("/work/copy"))
        assertTrue(draft.dirty)
        assertTrue(original.delete())
        assertThrows(GuestFileChanged::class.java) { save() }
        val substitute = folder.resolve("other").apply { writeText(draft.baseline) }
        Files.createSymbolicLink(original.toPath(), Paths.get("other"))
        assertThrows(GuestFileChanged::class.java) { guest.readDraft(file.path, state.canonical) }
        assertThrows(GuestFileChanged::class.java) { save() }
        assertEquals("saved", substitute.readText())
    }
}
