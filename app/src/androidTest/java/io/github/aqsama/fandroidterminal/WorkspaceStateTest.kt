// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import org.junit.Assert.*
import org.junit.Test

/** Navigation state must stay isolated without creating a terminal or touching a rootfs. */
class WorkspaceStateTest {
    @Test fun commandDraftsRemainSeparateAndClosedSessionsReleaseThem() {
        val state = WorkspaceState()
        state.command("one").text = "printf first"
        state.command("two").text = "printf second"
        assertEquals("printf first", state.command("one").text)
        state.retainSessions(setOf("two"))
        assertEquals("", state.command("one").text)
        assertEquals("printf second", state.command("two").text)
    }

    @Test fun returningToAnEnvironmentRetainsItsDirectoryAndUnsavedFile() {
        val state = WorkspaceState()
        state.draft("one").apply { directory = "/root/project"; path = "/root/project/note"; baseline = "old"; text = "unsaved" }
        state.draft("two").directory = "/tmp"
        assertEquals("/root/project", state.draft("one").directory)
        assertEquals("unsaved", state.draft("one").text)
        assertTrue(state.draft("one").dirty)
        assertNull(state.draft("two").path)
    }

    @Test fun closingAllSessionsKeepsFileDraftsButReleasesCommandText() {
        val workspace = WorkspaceState()
        val previous = workspace.command("one").apply { text = "unsent" }
        val draft = workspace.draft("one").apply { path = "/file"; text = "draft" }
        workspace.retainSessions(emptySet())
        assertNotSame(previous, workspace.command("one"))
        assertEquals("", workspace.command("one").text)
        assertSame(draft, workspace.draft("one"))
        assertTrue(draft.dirty)
        draft.baseline = "draft"
        assertFalse(draft.dirty)
    }

    @Test fun editorIsDirtyOnlyWhileAnActualFileDiffersFromItsBaseline() {
        val draft = WorkspaceState().draft("env")
        draft.text = "buffer"
        assertFalse(draft.dirty)
        draft.path = "/root/note"
        assertTrue(draft.dirty)
        draft.baseline = draft.text
        assertFalse(draft.dirty)
        draft.text = ""
        assertTrue(draft.dirty)
    }

    @Test fun rebindingSameServiceKeepsSelectionButNewGenerationDiscardsIt() {
        val state = WorkspaceState()
        state.bindServiceGeneration("generation-a", setOf("same-id"))
        state.startupHandled = "generation-a"
        state.selectedSessionId = "same-id"
        val command = state.command("same-id").apply { text = "unsent" }
        val editor = state.draft("disk").apply { path = "/notes"; text = "unsaved" }

        state.bindServiceGeneration("generation-a", setOf("same-id"))
        assertEquals("same-id", state.selectedSessionId)
        assertSame(command, state.command("same-id"))
        assertEquals("generation-a", state.startupHandled)

        state.bindServiceGeneration("generation-b", setOf("same-id"))
        assertNull(state.selectedSessionId)
        assertNull(state.startupHandled)
        assertEquals("", command.text)
        assertNotSame(command, state.command("same-id"))
        assertTrue(editor.dirty)
        assertSame(editor, state.draft("disk"))
    }

    @Test fun notificationPromptIsOnePerWorkspace() {
        val first = WorkspaceState()
        assertTrue(first.markNotificationPrompted())
        assertFalse(first.markNotificationPrompted())
        assertTrue(WorkspaceState().markNotificationPrompted())
    }

    @Test fun serviceAndBackupStateDoNotLeakToANewWorkspace() {
        val first = WorkspaceState().apply {
            selectedSessionId = "selected"
            startupHandled = "generation"
            unlockUri = "content://test/backup"
            pendingBackup = BackupRequest(listOf("input"), emptyList(), null, false)
        }
        first.retainSessions(setOf("selected"))
        assertEquals("generation", first.startupHandled)
        assertEquals("selected", first.selectedSessionId)
        assertEquals(listOf("input"), first.pendingBackup?.groups)
        val fresh = WorkspaceState()
        assertNull(fresh.selectedSessionId)
        assertNull(fresh.startupHandled)
        assertNull(fresh.pendingBackup)
        assertNull(fresh.unlockUri)
    }
}
