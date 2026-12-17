// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.material3.lightColorScheme
import io.github.aqsama.fandroidterminal.runtime.linux.GuestFiles
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class PatchSpotTest {
    private val cell = BookCell("Patch", PATCH_CELL, guest = "d1", directory = "/root/app")
    private val patch = "diff --git a/main.kt b/main.kt\nindex 1111111..2222222 100644\n--- a/main.kt\n+++ b/main.kt\n@@ -2,2 +2,2 @@\n existing\n-previous\n+بعد"
    @get:Rule val temp = TemporaryFolder()

    @Test fun openAfterReviewRequiresFreshCanonicalRowAndTheExactLandingLine() {
        val guest = GuestFiles(temp.root)
        val directory = temp.newFolder("root", "app")
        val source = directory.resolve("main.kt")
        val valid = "first\nexisting\nبعد\n"
        source.writeText(valid)
        val spot = requireNotNull(PatchSpot.from(cell, patch))
        val original = guest.list("/root/app").single()
        val landing = requireNotNull(spot.readFrom(guest))
        assertEquals("/root/app/main.kt", landing.path)
        assertEquals(0, landing.page)
        assertEquals(15, landing.offset)
        assertEquals(valid, landing.source)
        assertFalse(landing.toString().contains("existing"))
        source.writeText(valid + "another line")
        assertNull(spot.readFrom(guest, original))
        source.writeText("first\nexisting\nnot the same")
        assertNull(spot.readFrom(guest))
        val other = directory.resolve("elsewhere.kt")
        other.writeText(valid)
        Files.delete(source.toPath())
        Files.createSymbolicLink(source.toPath(), other.toPath().fileName)
        assertNull(spot.readFrom(guest))
        Files.delete(source.toPath())
        source.writeText(valid)
        assertNotNull(spot.readFrom(guest))
        Files.createSymbolicLink(directory.parentFile.resolve("alias").toPath(), directory.toPath().fileName)
        val aliased = requireNotNull(PatchSpot.from(cell.copy(directory = "/root/alias"), patch))
        assertNull(aliased.readFrom(guest))
        assertEquals(2, guest.reviewedListing("/root/app", guarded = true).size)
        assertThrows(GuestFileChanged::class.java) { guest.reviewedListing("/root/alias", guarded = true) }
    }

    @Test fun trailOnlyRevisitsTheLatestCompletedMatchesInTheChosenProject() {
        val current = BookResult("now", cell, "Done", patch, false, true, false, exitCode = 0)
        val status = current.copy(session = "status", cell = cell.copy(command = STATUS_CELL))
        val summary = current.copy(session = "summary", cell = cell.copy(command = CHANGES_CELL))
        val page = BookPage(cell, "Debian", current, previous = listOf(
            status.copy(session = "failed", success = false),
            status.copy(session = "running", working = true),
            status.copy(session = "foreign", cell = status.cell.copy(directory = "/other")),
            status.copy(session = "owner", cell = status.cell.copy(guest = "other")),
            status.copy(session = "input", cell = status.cell.copy(argument = "private")),
            summary, status, status.copy(session = "old"), current,
        ))
        assertEquals(listOf(status, summary), page.checkTrail())
        assertTrue(page.copy(edits = true).checkTrail().isEmpty())
        assertTrue(page.copy(result = null).checkTrail().isEmpty())
    }

    private val file = GuestFiles.Entry("main.kt", false, false, 24, 0)

    @Test fun patchLinesPreserveTextAndUseExactSourcePosition() {
        val styled = patchText(patch, lightColorScheme())
        assertEquals(patch, styled.text)
        assertTrue(styled.spanStyles.size >= 7)
        val spot = requireNotNull(PatchSpot.from(cell, patch))
        assertEquals(3, spot.line)
        assertEquals(0 to 17, spot.locate("first\r\nexisting\r\nبعد\r\n"))
        assertNull(spot.locate("first\nexisting\nmoved\nبعد\n"))
        assertNull(spot.locate("first\rextra\nexisting\nبعد\n"))
        assertNull(spot.locate("first\nexisting\nبعد\r"))
        assertTrue(spot.matches("/root/app", file))
        assertFalse(spot.matches("/root/other", file))
        assertFalse(spot.matches("/root/app", file.copy(link = true)))
        assertFalse(spot.matches("/root/app", file.copy(directory = true)))
        assertFalse(spot.matches("/root/app", file.copy(name = "other.kt")))
        assertFalse(spot.toString().contains("main.kt"))
    }

    @Test fun unsupportedNamesOldContentAndOtherCommandsNeverBecomeFileActions() {
        for (name in listOf("../main.kt", "src/main.kt", ".hidden", "-help", "name with spaces", "fake\nname", "x\u202ey")) {
            assertNull(PatchSpot.from(cell, patch.replace("main.kt", name)))
        }
        assertNull(PatchSpot.from(cell.copy(command = STATUS_CELL), patch))
        assertNull(PatchSpot.from(cell.copy(guest = null), patch))
        assertNull(PatchSpot.from(cell, patch.replace("+++ b/main.kt", "+++ b/other.kt")))
        assertNull(PatchSpot.from(cell, patch.replace("+2,2", "+9000000,2")))
        assertNull(PatchSpot.from(cell, patch.take(10)))
        assertNull(PatchSpot.from(cell, patch.repeat(500)))
        assertNull(PatchSpot.from(cell, patch)?.locate("first\nexisting\n"))
    }

    @Test fun cursorAtStartOfPageTwoUsesPageTwo() {
        val spot = requireNotNull(PatchSpot.from(cell, patch.replace("+2,2", "+120,2")))
        assertEquals(1 to 0, spot.locate("x\n".repeat(120) + "بعد\n"))
    }

    @Test fun resolvingOrUnpinningADraftExpiresOnlyTheReminder() {
        val workspace = WorkspaceState()
        val draft = workspace.draft("d1")
        draft.startEditor("/root/a", "/root/a", "before")
        draft.text = "after"
        val normal = requireNotNull(ToolReturn.from(Screen.Files("d1"), "d1", workspace))
        assertTrue(workspace.pinDraft("d1", draft.files.editorIdentity))
        val pin = requireNotNull(workspace.returnPoint)
        assertFalse(pin.expired(workspace))
        draft.text = "before"
        assertTrue(pin.expired(workspace))
        assertFalse(pin.prepareOpen(workspace))
        assertFalse(normal.expired(workspace))
        assertFalse(draft.files.reviewPinned)
        draft.text = "new edit"
        assertTrue(pin.expired(workspace))
        assertTrue(normal.prepareOpen(workspace))
    }

    @Test fun inAppReminderNeverOverwritesAnotherPinAndNeverSaves() {
        val workspace = WorkspaceState()
        val draft = workspace.draft("d1")
        draft.startEditor("/root/a", "/root/a", "old")
        val editor = draft.files.editorIdentity
        assertFalse(workspace.pinDraft("d1", editor))
        draft.text = "new"
        assertTrue(workspace.pinDraft("d1", editor))
        assertSame(draft, workspace.returnPoint?.draftFor(workspace))
        val waiting = workspace.draft("d2")
        waiting.startEditor("/root/b", "/root/b", "base")
        waiting.text = "another"
        assertTrue(workspace.canPinDraft("d2"))
        assertTrue(workspace.pinDraft("d2", waiting.files.editorIdentity))
        assertSame(draft, workspace.returnPoint?.draftFor(workspace))
        assertTrue(waiting.files.reviewPinned)
        val pin = requireNotNull(workspace.returnPoint)
        assertEquals("old", draft.baseline)
        workspace.returnPoint = ToolReturn.from(Screen.Packages("d1"), "d1", workspace)
        workspace.clearReturn(pin)
        assertTrue(draft.files.reviewPinned)
        assertNotNull(workspace.returnPoint)
        draft.files.resetEditorIdentity()
        assertFalse(workspace.pinDraft("d1", editor))
        assertFalse(draft.files.reviewPinned)
    }
}
