// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.annotation.UiThreadTest
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise workspace lifetimes without launching a terminal, requesting access, or touching a rootfs. */
@RunWith(AndroidJUnit4::class)
class WorkspaceStateTest {
    private fun WorkspaceState.edit(guest: String, directory: String, name: String): EditorDraft =
        draft(guest).apply {
            this.directory = directory
            path = "$directory/$name"
            baseline = "old $name"
            text = "draft $name"
        }

    private fun assertEmpty(command: CommandDraft) = assertEquals("", command.text)

    @Test fun authoritativeSessionSnapshotsKeepOnlyTheSurvivingCommandBuffers() {
        val workspace = WorkspaceState()
        val sessions = listOf("one", "two", "three")
        val original = sessions.associateWith { id -> workspace.command(id).apply { text = "printf $id" } }
        for ((id, draft) in original) assertEquals("printf $id", draft.text)

        workspace.selectedSessionId = "one"
        val editor = workspace.edit("one", "/root", "note")
        val snapshots = listOf(setOf("one", "three"), setOf("three"), emptySet(), setOf("one"))
        val selections = listOf("one", null, null, null)
        var surviving = sessions.toSet()
        for ((index, snapshot) in snapshots.withIndex()) {
            workspace.retainSessions(snapshot)
            surviving = surviving.intersect(snapshot)
            assertEquals(selections[index], workspace.selectedSessionId)
            assertSame(editor, workspace.draft("one"))
            assertTrue(editor.dirty)
            for ((id, draft) in original) {
                val current = workspace.command(id)
                if (id in surviving) {
                    assertSame(draft, current)
                    assertEquals("printf $id", current.text)
                } else {
                    assertNotSame(draft, current)
                    assertEmpty(draft)
                    assertEmpty(current)
                }
            }
        }
    }

    @Test fun guestSwitchingPreservesEachDirectoryEditorAndBaseline() {
        val workspace = WorkspaceState()
        val first = workspace.edit("one", "/root/project", "note")
        val second = workspace.draft("two").apply { directory = "/tmp" }
        assertNull(second.path)
        assertFalse(second.dirty)
        val third = workspace.edit("three", "/srv/data", "note")

        for ((id, expected, directory) in listOf(Triple("one", first, "/root/project"), Triple("three", third, "/srv/data"))) {
            val draft = workspace.draft(id)
            assertSame(expected, draft)
            assertEquals(directory, draft.directory)
            assertEquals("$directory/note", draft.path)
            assertEquals("draft note", draft.text)
            assertEquals("old note", draft.baseline)
            assertTrue(draft.dirty)
        }
        first.baseline = first.text
        assertFalse(workspace.draft("one").dirty)
        assertTrue(workspace.draft("three").dirty)
        assertEquals("/tmp", workspace.draft("two").directory)
        assertNull(workspace.draft("two").path)
    }

    @Test fun editorDirtinessDependsOnAnOpenFileAndExactBaselineText() {
        val cases = listOf(
            Triple(null, "buffer", ""),
            Triple("/root/note", "buffer", ""),
            Triple("/root/note", "buffer", "buffer"),
            Triple("/root/note", "", "buffer"),
            Triple("/root/note", "a\n", "a"),
        )
        val expected = listOf(false, true, false, true, true)
        val editor = WorkspaceState().draft("env")
        for ((index, case) in cases.withIndex()) {
            editor.path = case.first
            editor.text = case.second
            editor.baseline = case.third
            assertEquals("editor state $index", expected[index], editor.dirty)
        }
    }

    @Test fun newServiceGenerationRejectsOldLaunchCallbackEvenWhenASessionIdIsReused() {
        val workspace = WorkspaceState()
        val reused = setOf("same-id")
        workspace.bindServiceGeneration("generation-a", reused)
        workspace.startupHandled = "generation-a"
        workspace.selectedSessionId = "same-id"
        val command = workspace.command("same-id").apply { text = "unsent" }
        val editor = workspace.edit("disk", "/root", "notes")
        val ticket = requireNotNull(workspace.launchSlot.claim())

        workspace.bindServiceGeneration("generation-a", reused)
        assertTrue(workspace.ownsGeneration("generation-a"))
        assertEquals("same-id", workspace.selectedSessionId)
        assertSame(command, workspace.command("same-id"))
        assertEquals("unsent", command.text)
        assertEquals("generation-a", workspace.startupHandled)
        assertTrue(workspace.launchSlot.owns(ticket))

        workspace.bindServiceGeneration("generation-b", reused)
        assertFalse(workspace.ownsGeneration("generation-a"))
        assertTrue(workspace.ownsGeneration("generation-b"))
        assertNull(workspace.selectedSessionId)
        assertNull(workspace.startupHandled)
        assertNotSame(command, workspace.command("same-id"))
        assertEmpty(workspace.command("same-id"))
        assertEmpty(command)
        assertSame(editor, workspace.draft("disk"))
        assertTrue(editor.dirty)

        val fresh = requireNotNull(workspace.launchSlot.claim())
        workspace.launchSlot.finish(ticket, LaunchResult("generation-a", Screen.Terminal, null, id = "same-id"))
        assertTrue(workspace.launchSlot.owns(fresh))
        assertNull(workspace.launchSlot.result)
    }

    @Test fun notificationBackupAndServiceStateArePrivateToTheirWorkspace() {
        val original = WorkspaceState().apply {
            selectedSessionId = "selected"
            startupHandled = "generation"
            unlockUri = "content://test/backup"
            unlockError = "try again"
            backupResult = "Saved"
            pendingBackup = BackupRequest(listOf("input"), emptyList(), null, false)
        }
        assertTrue(original.markNotificationPrompted())
        assertFalse(original.markNotificationPrompted())
        original.retainSessions(setOf("selected"))
        assertEquals("generation", original.startupHandled)
        assertEquals("selected", original.selectedSessionId)
        assertEquals(listOf("input"), original.pendingBackup?.groups)
        assertEquals("content://test/backup", original.unlockUri)
        val fresh = WorkspaceState()
        assertTrue(fresh.markNotificationPrompted())
        assertFalse(fresh.markNotificationPrompted())
        assertNull(fresh.selectedSessionId)
        assertNull(fresh.startupHandled)
        assertNull(fresh.pendingBackup)
        assertNull(fresh.unlockUri)
        assertNull(fresh.unlockError)
        assertNull(fresh.backupResult)
    }

    @UiThreadTest
    @Test fun onlyClearingTheViewModelStoreWipesHeldWorkspaceDraftsAndBackupState() {
        val store = ViewModelStore()
        fun obtain() = ViewModelProvider(store, ViewModelProvider.NewInstanceFactory())[WorkspaceState::class.java]
        try {
            val workspace = obtain()
            val command = workspace.command("session").apply { text = "do not send" }
            val editor = workspace.edit("guest", "/root/project", "note")
            val request = BackupRequest(listOf("appearance"), listOf("guest"), "fixture", true)
            workspace.pendingBackup = request
            workspace.unlockUri = "content://test/restore"
            workspace.unlockError = "try again"
            workspace.backupResult = "Ready"

            val reused = obtain()
            assertSame(workspace, reused)
            assertSame(request, reused.pendingBackup)
            assertSame(editor, reused.draft("guest"))
            assertSame(command, reused.command("session"))
            assertTrue(editor.dirty)

            store.clear()
            assertEmpty(command)
            assertEquals("/root", editor.directory)
            assertNull(editor.path)
            assertEquals("", editor.text)
            assertEquals("", editor.baseline)
            assertFalse(editor.dirty)
            assertNull(workspace.pendingBackup)
            assertNull(workspace.unlockUri)
            assertNull(workspace.unlockError)
            assertNull(workspace.backupResult)
            assertNotSame(workspace, obtain())
        } finally {
            store.clear()
        }
    }

    @Test fun sessionRanksAreScopedToTheBoundRosterAndServiceGeneration() {
        val state = WorkspaceState()
        val ids = setOf("first", "second", "third")
        state.bindServiceGeneration("a", ids)
        listOf("first", "second", "first", "third").forEach { state.selectedSessionId = it }
        assertEquals(listOf("third", "first", "second"), state.recentSessionIds)
        state.retainSessions(setOf("first", "third"))
        assertEquals(listOf("third", "first"), state.recentSessionIds)
        state.bindServiceGeneration("b", ids)
        assertTrue(state.recentSessionIds.isEmpty())
        assertNull(state.selectedSessionId)
    }
}
