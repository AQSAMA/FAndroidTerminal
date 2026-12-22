// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import org.junit.Assert.*
import org.junit.Test

class GuestFilesLiveStateTest {
    private val file = LiveFilesLocation("debian", "service-1", "/work/app.txt", true)
    private val folder = file.copy(path = "/work", preview = false)

    @Test fun expansionReusesTheLocationButNotItsProofOrTheWritableFolder() {
        val draft = EditorDraft().apply { directory = "/root" }
        draft.files.openLive(file)
        assertEquals(file, draft.files.liveLocation("debian", "service-1", "/work"))
        assertEquals("/root", draft.directory)
        assertNull(draft.path)
        assertFalse(draft.files.canRequestLiveEditor)
        assertEquals(folder.copy(generation = "service-2"),
            draft.files.liveLocation("debian", "service-2", "/work"))
        assertEquals(folder.copy(guest = "ubuntu"),
            draft.files.liveLocation("ubuntu", "service-1", "/work"))
    }

    @Test fun onlyTheCurrentVerifiedPreviewCanConsumeItsOneShotReviewRequest() {
        val state = GuestFilesState()
        val proof = Any()
        state.openLive(file)
        assertFalse(state.requestLiveEditor())
        state.publishLiveEditor(file, proof, available = true)
        assertTrue(state.requestLiveEditor())
        assertFalse(state.requestLiveEditor())
        assertFalse(state.takeLiveEditorRequest(file, Any()))
        assertTrue(state.takeLiveEditorRequest(file, proof))
        assertFalse(state.takeLiveEditorRequest(file, proof))
    }

    @Test fun navigatingAwayRevokesReviewEvenIfTheSamePathIsReopened() {
        val state = GuestFilesState()
        val proof = Any()
        state.openLive(file)
        state.publishLiveEditor(file, proof, available = true)
        assertTrue(state.requestLiveEditor())
        state.openLive(folder)
        state.openLive(file)
        state.publishLiveEditor(file, Any(), available = true)
        assertFalse(state.takeLiveEditorRequest(file, proof))
        assertNull(state.liveEditorRequest)
    }

    @Test fun oldPaneDisposingCannotClearNewPaneAndResetCannotKeepARequest() {
        val state = GuestFilesState()
        val first = Any()
        val second = Any()
        state.openLive(file)
        state.publishLiveEditor(file, first, available = true)
        assertTrue(state.requestLiveEditor())
        state.publishLiveEditor(file, second, available = true)
        assertFalse(state.takeLiveEditorRequest(file, first))
        state.revokeLiveEditor(first)
        assertTrue(state.requestLiveEditor())
        state.reset()
        assertFalse(state.canRequestLiveEditor)
        assertFalse(state.takeLiveEditorRequest(file, second))
        assertEquals(folder, state.liveLocation("debian", "service-1", "/work"))
    }

    @Test fun folderAndMetadataAloneNeverAuthorizeReview() {
        val state = GuestFilesState()
        state.openLive(folder)
        state.publishLiveEditor(folder, Any(), available = true)
        state.publishLiveEditor(file, Any(), available = true)
        assertFalse(state.canRequestLiveEditor)
    }
}
