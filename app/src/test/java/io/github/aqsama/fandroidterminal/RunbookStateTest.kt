// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import org.junit.Assert.*
import org.junit.Test

class RunbookStateTest {
    @Test fun builtInGitChecksDoNotOpenAPagerOrExternalDiffHelper() {
        for (command in listOf(STATUS_CELL, CHANGES_CELL, PATCH_CELL)) {
            assertTrue(command.startsWith("git --no-pager "))
            if (command != STATUS_CELL) {
                assertTrue(command.contains(" --no-ext-diff "))
                assertTrue(command.endsWith(" --no-textconv -- ."))
                assertTrue(command.contains(" --relative "))
            }
        }
        // Saved or user-entered commands must not be rewritten as a built-in.
        assertFalse(BookCell("Status", "git status --short --branch", guest = "d1").directCheck())
    }

    @Test fun pendingEditorOrWorkspaceOperationMustKeepPatchConsole() {
        val draft = EditorDraft()
        assertTrue(draft.canAcceptBookFolder("/root/project", false))
        assertFalse(draft.canAcceptBookFolder("/root/project", true))
        assertFalse(draft.canAcceptBookFolder("/shared", false))
        draft.files.running = "saving"
        assertFalse(draft.canAcceptBookFolder("/root/project", false))
        draft.files.running = null
        draft.startEditor("/root/other/filename", "/root/other/filename", "text")
        assertFalse(draft.canAcceptBookFolder("/root/project", false))
        assertEquals("/root/other/filename", draft.path)
    }

    @Test fun patchToFilesOfferRequiresOneCompleteAndOwnedFinishedPatch() {
        val cell = BookCell("Patch", PATCH_CELL, guest = "d1", directory = "/root/app")
        val result = BookResult("s1", cell, "Done", "unknown filename", false, true, false, exitCode = 0)
        assertTrue(result.canHandOffToFiles("s1", true))
        assertFalse(result.canHandOffToFiles("s2", true))
        assertFalse(result.canHandOffToFiles(null, true))
        assertFalse(result.canHandOffToFiles("s1", false))
        for (bad in listOf(result.copy(working = true), result.copy(truncated = true),
            result.copy(exitCode = 1), result.copy(released = true), result.copy(cell = cell.copy(argument = "s")),
            result.copy(cell = cell.copy(command = STATUS_CELL)), result.copy(cell = cell.copy(directory = "/proc")))) {
            assertFalse(bad.canHandOffToFiles("s1", true))
        }
    }

    @Test fun resumeDraftCanOnlyRevealTheEditorThatSuppliedTheShortcut() {
        val draft = EditorDraft().apply {
            path = "/root/project/token"
            text = "pending"
            files.browsingLiveWithDraft = true
        }
        val card = BookDraft("d1", "Guest", false, "token", identity = draft.files.editorIdentity)
        assertTrue(card.prepare(draft))
        assertFalse(draft.files.browsingLiveWithDraft)
        assertTrue(draft.dirty)
        assertFalse(card.toString().contains("token"))
        draft.files.browsingLiveWithDraft = true
        draft.files.running = "active"
        assertFalse(card.prepare(draft))
        draft.files.running = null
        draft.files.editorIdentity = Any()
        assertFalse(card.prepare(draft))
        assertTrue(draft.files.browsingLiveWithDraft)
        assertEquals("pending", draft.text)
    }

    @Test fun anOldEditorCannotChangeTheRestoredDraftAndSameFrameChangesCompose() {
        val state = RunbookState()
        val a = BookCell("Scratch", guest = "a", directory = "/root")
        val b = BookCell("Scratch", guest = "b", directory = "/root")
        state.load(a)
        val old = state.editorTicket
        state.editField(old, a) { it.commandEdit("echo A") }
        state.editField(old, a) { it.argumentEdit("A") }
        assertTrue(state.switchProject(b))
        val other = state.editorTicket
        state.editField(other, b) { it.commandEdit("echo B") }
        assertTrue(state.switchProject(a))
        state.editField(other, b) { it.commandEdit("late B") }
        state.editField(old, a) { it.commandEdit("late A") }
        assertEquals(a.copy(command = "echo A", argument = "A"), state.cell)
        assertTrue(state.changed)
    }

    @Test fun chainingAResultCreatesAnUnfinishedTaskBeforeTheFirstKeystroke() {
        val state = RunbookState()
        val item = BookCell("Count", COUNT_CELL, "temporary result", showsArgument = true)
        assertTrue(state.choose(item, null, draft = true))
        assertTrue(state.pending(BookCell("Other", "date")))
        assertTrue(state.switchProject(BookCell("Guest", guest = "a", directory = "/root")))
        assertTrue(state.switchProject(BookCell("Android")))
        assertEquals(item, state.cell)
        assertTrue(state.changed)
    }

    @Test fun aCopiedOrTypedCheckDoesNotGrantReceiptConsent() {
        val item = BookCell("Status", STATUS_CELL, guest = "debian", directory = "/root/app")
        fun request(value: BookCell, check: Boolean = false) = BookPrompt.Review(
            value, "Linux", 1, canRetain = true, fromCheck = check).keepByDefault
        assertTrue(request(item, check = true))
        assertFalse(request(item))
        assertFalse(request(item.copy(title = "Saved task")))
        assertFalse(request(item.copy(showsArgument = true), check = true))
        assertFalse(request(item.copy(command = PATCH_CELL), check = true))
        assertFalse(request(item.commandEdit("test").commandEdit(STATUS_CELL)))
    }

    @Test fun reviewShortcutIsScopedAndFailsClosedOnDraftChanges() {
        val original = BookCell("Scratch", guest = "a", directory = "/root/app")
        val check = original.copy(title = "Patch", command = PATCH_CELL)
        val review = BookPrompt.Review(check, "Linux", 1, source = original)
        assertTrue(review.matches(original, false))
        assertFalse(review.matches(original, true))
        assertFalse(review.matches(original.copy(guest = "b"), false))
        assertFalse(review.matches(original.copy(directory = "/root"), false))
        assertFalse(check.canFinishAsText())
        val untrusted = check.copy(command = "echo something")
        assertFalse(BookPrompt.Review(untrusted, "Linux", 1, source = original).matches(original, false))
        assertFalse(check.copy(argument = "unexpected").directCheck())
        assertFalse(check.copy(directory = "/root/../etc").directCheck())
        val custom = BookPrompt.Review(untrusted, "Linux", 1)
        assertTrue(custom.matches(untrusted, true))
        assertFalse(custom.matches(untrusted.copy(command = "echo changed"), true))
    }

    @Test fun patchStepNeverBuildsACommandFromOutput() {
        val cell = BookCell("Diff", CHANGES_CELL, guest = "a", directory = "/root/app")
        val stat = BookResult("job", cell, "Done", "weird filenames", false, true, false)
        assertEquals(ProjectStep.Patch, stat.nextStep())
        assertNull(stat.copy(output = "").nextStep())
        assertNull(stat.copy(working = true).nextStep())
        assertNull(stat.copy(cell = cell.copy(command = PATCH_CELL)).nextStep())
    }

    @Test fun switchProjectsNeverMovesAnUnsavedCommandOrInputAndReturnsItIntact() {
        val state = RunbookState()
        val local = BookCell("Task", "sha256sum", "private", showsArgument = true)
        state.edit(local)
        val folder = BookCell("Task", guest = "linux", directory = "/root/app")
        assertTrue(state.switchProject(folder))
        assertEquals(folder, state.cell)
        assertFalse(state.changed)
        assertTrue(state.pending(local))
        val draft = folder.copy(command = "git status")
        state.edit(draft)
        assertTrue(state.switchProject(BookCell("Task")))
        assertEquals(local, state.cell)
        assertTrue(state.changed)
        assertTrue(state.switchProject(folder))
        assertEquals(draft, state.cell)
        assertTrue(state.changed)
        assertFalse(state.switchProject(BookCell("Task", guest = "linux", directory = "/root/../etc")))
        assertFalse(state.switchProject(BookCell("Task", directory = "/root/app")))
        assertEquals(draft, state.cell)
    }

    @Test fun aFullShelfDoesNotSilentlyDropWork() {
        val state = RunbookState()
        fun folder(index: Int) = BookCell("Task", guest = "linux", directory = "/root/project$index")
        for (index in 0..SESSION_LIMIT) {
            assertTrue(state.switchProject(folder(index)))
            state.edit(folder(index).copy(command = "echo $index"))
        }
        assertFalse(state.switchProject(folder(99)))
        assertEquals("echo $SESSION_LIMIT", state.cell?.command)
        assertTrue(state.switchProject(folder(0)))
        assertEquals("echo 0", state.cell?.command)
    }

    @Test fun rejectedEditsBlockSubmissionUntilEachFieldIsCorrected() {
        val cell = BookCell("Count", COUNT_CELL, "original", showsArgument = true)
        val over = "x".repeat(4097)
        val invalid = cell.commandEdit(over).argumentEdit(over)
        assertTrue(invalid.rejected)
        assertEquals(cell.command, invalid.command)
        assertEquals(cell.argument, invalid.argument)
        assertTrue(invalid.argumentEdit("edited").rejected)
        assertTrue(invalid.commandEdit("new").rejected)
        assertFalse(invalid.commandEdit("new").argumentEdit("edited").rejected)
    }

    @Test fun sameTaskTokensAreTransientAndBoundToEveryInput() {
        fun tag(command: String, argument: String, guest: String = "a", folder: String? = null) =
            NotebookCellCommand(command, argument).taskToken(guest, folder)
        val original = tag("a", "bc")
        assertArrayEquals(original, tag("a", "bc", folder = "/root"))
        assertFalse(original.contentEquals(tag("ab", "c")))
        assertFalse(original.contentEquals(tag("a", "bc", "b")))
        assertFalse(original.contentEquals(tag("a", "bc", folder = "/tmp")))
    }

    @Test fun editingInputDoesNotRewriteTheExecutedSnapshot() {
        val model = RunbookState()
        val value = BookCell("Count", COUNT_CELL, "original", showsArgument = true)
        model.record("job", value)
        model.edit(value.copy(argument = "different"))
        assertEquals("original", model.cells["job"]?.argument)
        assertTrue(model.changed)
        model.retain(setOf("other-job"))
        assertNull(model.current)
        assertTrue(model.cells.isEmpty())
        assertEquals("different", model.cell?.argument)
    }

    @Test fun revisitingAProjectDoesNotRetargetPreviousOutput() {
        val model = RunbookState()
        val one = BookCell("Status", "git status", guest = "first", directory = "/root/app")
        val two = one.copy(guest = "second")
        model.record("session", one)
        model.load(two)
        assertEquals(two, model.cell)
        assertNull(model.current)
        assertEquals(one, model.cells["session"])
        model.load(one, "session")
        assertEquals("session", model.current)
        assertFalse(model.changed)
    }

    @Test fun sameNameAndCommonPrefixStillHaveDistinctConsentLabels() {
        val one = LinuxEnvironment("abcdef01-a", "Code\u202e", state = "Ready")
        val two = LinuxEnvironment("abcdef01-b", "Code\u202e", state = "Ready")
        val peers = listOf(one, two)
        val first = bookGuestLabel(one, peers)
        assertFalse(first.contains('\u202e'))
        assertTrue(first.contains(one.id))
        assertNotEquals(first, bookGuestLabel(two, peers))
    }

    @Test fun followUpActionsRequireAnExactKnownCheckAndAnExitCode() {
        val cell = BookCell("Status", STATUS_CELL, guest = "linux", directory = "/root/project")
        val result = BookResult("1", cell, "Exit", "git not found", false, true, false)
        assertEquals(ProjectStep.Changes, result.nextStep())
        assertNull(result.copy(working = true).nextStep())
        val problem = result.copy(success = false, exitCode = 127)
        assertEquals(ProjectStep.FindGit, problem.nextStep())
        assertEquals(ProjectStep.Folder, problem.copy(exitCode = 128).nextStep())
        assertNull(problem.copy(cell = cell.copy(guest = null)).nextStep())
        assertNull(problem.copy(cell = cell.copy(command = "echo arbitrary")).nextStep())
    }

    @Test fun closingConsolesRetainsOnlyExplicitlyKeptResultsWithoutEvictingOlderRuns() {
        val model = RunbookState()
        val value = BookCell("Status", STATUS_CELL, guest = "first", directory = "/root/app")
        model.record("closed", value)
        model.record("kept", value)
        val receipt = HeldResult("kept", value, 0, "private", false)
        assertTrue(model.shelf.place(listOf(receipt)))
        assertFalse(model.shelf.place(listOf(receipt)))
        model.retain(emptySet())
        assertEquals("kept", model.current)
        assertEquals(setOf("kept"), model.cells.keys.toSet())
        assertFalse(model.shelf.remove(HeldResult("kept", value, 0, "private", false)))
        assertEquals(SESSION_LIMIT - 1, model.shelf.available)
        assertFalse(model.shelf.place((1..SESSION_LIMIT).map { HeldResult("more$it", value, 1, "", true) }))
        assertSame(receipt, model.shelf["kept"])
        assertFalse(receipt.toString().contains("private"))
        assertTrue(model.shelf.remove(receipt))
        model.retain(emptySet())
        assertTrue(model.cells.isEmpty())
        assertNull(model.current)
    }

    @Test fun snippetsNeverCarryInputsOrPrivilegesFromASelectedTerminal() {
        val origin = BookCell("Previous", "pwd", "do not reuse", "d1", "/root/work")
        val item = requireNotNull(snippetTask(COUNT_CELL, origin, "New"))
        assertEquals("d1", item.guest)
        assertEquals("/root/work", item.directory)
        assertTrue(item.showsArgument)
        assertTrue(item.argument.isEmpty())
        assertNull(snippetTask("echo hi\nls", origin, "Example"))
        assertNull(snippetTask("-c pwd", origin, "Example"))
        assertNull(snippetTask("echo \u202ehidden", origin, "Example"))
        assertEquals("do not reuse", origin.argument)
    }

    @Test fun diagnosticStringsAreNotAnotherChannelForInputsOrOutput() {
        val cell = BookCell("secret-title", "secret-command", "secret-input", "secret-guest", "/secret-folder")
        val result = BookResult("id", cell, "ok", "secret-output", false, true, true)
        val page = BookPage(cell, "secret-target", result)
        val prompt = BookPrompt.Review(cell, "secret-target", 1L)
        val chain = BookPrompt.Chain("secret-output")
        for (entry in listOf(cell, result, page, prompt, chain)) assertFalse(entry.toString().contains("secret-"))
    }

    @Test fun releasePolicyIsAnExplicitSingleSessionChoiceOnlyForKnownLinuxChecks() {
        val model = RunbookState()
        val item = BookCell("Status", STATUS_CELL, guest = "work")
        model.record("full", item)
        assertFalse(model.requestedReceipt("full", item))
        model.record("text", item, textOnly = true)
        assertTrue(model.requestedReceipt("text", item))
        assertFalse(model.requestedReceipt("text", item.copy(guest = "other")))
        model.keepConsole("text")
        assertFalse(model.requestedReceipt("text", item))
        for (custom in listOf(item.copy(command = "git status; pwd"), item.copy(guest = null), item.copy(argument = "x"))) {
            model.record("custom", custom, textOnly = true)
            assertFalse(model.requestedReceipt("custom", custom))
        }
        assertTrue(item.sameCommand(item.copy(title = "Alias", directory = "/root")))
        assertFalse(item.sameCommand(item.copy(directory = "/root/app")))
    }
}
