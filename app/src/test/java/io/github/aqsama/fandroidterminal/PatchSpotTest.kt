// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.material3.lightColorScheme
import io.github.aqsama.fandroidterminal.runtime.linux.GuestFiles
import org.junit.Assert.*
import org.junit.Test

class PatchSpotTest {
    private val cell = BookCell("Patch", PATCH_CELL, guest = "d1", directory = "/root/app")
    private val patch = "diff --git a/main.kt b/main.kt\nindex 1111111..2222222 100644\n--- a/main.kt\n+++ b/main.kt\n@@ -2,2 +2,2 @@\n existing\n-previous\n+بعد"
    private val file = GuestFiles.Entry("main.kt", false, false, 24, 0)

    @Test fun patchLinesPreserveTextAndUseExactSourcePosition() {
        val styled = patchText(patch, lightColorScheme())
        assertEquals(patch, styled.text)
        assertTrue(styled.spanStyles.size >= 7)
        val spot = requireNotNull(PatchSpot.from(cell, patch))
        assertEquals(3, spot.line)
        assertEquals(0 to 17, spot.locate("first\r\nexisting\r\nبعد\r\n"))
        assertNull(spot.locate("first\nexisting\nmoved\nبعد\n"))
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
