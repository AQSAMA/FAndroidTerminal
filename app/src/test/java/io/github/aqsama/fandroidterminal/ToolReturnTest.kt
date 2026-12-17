// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import org.junit.Assert.*
import org.junit.Test

class ToolReturnTest {
    @Test fun aDraftShortcutRevealsOnlyItsEditorWithoutApplyingChangesOrClearingConflicts() {
        val workspace = WorkspaceState()
        val draft = workspace.draft("one")
        draft.startEditor("/work/a", "/work/a", "before")
        draft.text = "after"
        draft.files.offset = 3
        draft.files.conflict = true
        val target = requireNotNull(ToolReturn.from(Screen.Files("one"), "one", workspace))
        assertFalse(target.toString().contains("/work/a"))
        assertFalse(target.toString().contains("after"))
        draft.files.browsingLiveWithDraft = true
        draft.text = "latest"
        assertTrue(target.prepareOpen(workspace))
        assertSame(draft, target.draftFor(workspace))
        assertFalse(draft.files.browsingLiveWithDraft)
        assertEquals("latest", draft.text)
        assertEquals("before", draft.baseline)
        assertEquals(3, draft.files.offset)
        assertTrue(draft.files.conflict)
        assertTrue(draft.dirty)
        assertNull(draft.files.running)

        draft.startEditor("/work/a", "/work/a", "replacement")
        draft.files.browsingLiveWithDraft = true
        assertTrue(target.expired(workspace))
        assertFalse(target.prepareOpen(workspace))
        assertTrue(draft.files.browsingLiveWithDraft)
        assertNull(target.draftFor(workspace))
        assertNull(target.draftFor(WorkspaceState()))
    }

    @Test fun genericToolPinsNeverCaptureLaterEditsOrAnEditorFromAnotherGuest() {
        val workspace = WorkspaceState()
        workspace.draft("other").startEditor("/x", "/x", "data")
        val point = requireNotNull(ToolReturn.from(Screen.Files("one"), "one", workspace))
        val draft = workspace.draft("one")
        draft.startEditor("/x", "/x", "data")
        draft.files.browsingLiveWithDraft = true
        assertNull(point.draftFor(workspace))
        assertTrue(point.prepareOpen(workspace))
        assertTrue(draft.files.browsingLiveWithDraft)
        // Reviewing another live preview must not silently present Stop controls for a hidden draft.
        assertNull(ToolReturn.from(Screen.Files("one"), "one", workspace)?.draftFor(workspace))
        assertNull(ToolReturn.from(Screen.Packages("one"), "one", workspace)?.draftFor(workspace))
        assertNull(ToolReturn.from(Screen.Files("other"), "one", workspace))
    }

    @Test fun destinationsCannotMoveEditsAcrossGuests() {
        assertNull(ToolReturn.from(Screen.Files("one"), "two"))
        assertNull(ToolReturn.from(Screen.Environment("one"), "two"))
        assertNull(ToolReturn.from(Screen.Terminal, "one"))
        assertNull(ToolReturn.from(Screen.Environments, null))
        assertEquals(Screen.Files("one"), ToolReturn.from(Screen.Files("one"), "one")?.screen)
    }

    @Test fun returningFromACombinedPackageCatalogKeepsOnlyTheReviewedTarget() {
        val target = ToolReturn.from(Screen.Packages(null, "git"), "two")
        assertEquals(Screen.Packages("two", "git"), target?.screen)
    }

    @Test fun splitDraftSurvivesItsLastShellAndReturnsOnlyToItsOwnFiles() {
        val files = Screen.Files("original")
        val point = requireNotNull(ToolReturn.from(files, "original"))
        org.junit.Assert.assertEquals(files, point.afterReview(true, 0, Screen.Terminal))
        org.junit.Assert.assertNull(point.afterReview(true, 1, Screen.Terminal))
        org.junit.Assert.assertNull(point.afterReview(true, 0, Screen.Files("other")))
        org.junit.Assert.assertNull(point.afterReview(false, 0, Screen.Terminal))
        org.junit.Assert.assertNull(ToolReturn.from(Screen.Packages("other"), "other")?.afterReview(true, 0, Screen.Terminal))
    }
}
