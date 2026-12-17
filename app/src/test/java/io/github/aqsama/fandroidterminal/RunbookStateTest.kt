// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import org.junit.Assert.*
import org.junit.Test

class RunbookStateTest {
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
