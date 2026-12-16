// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.linux.ReadOnlyGuestFiles

/**
 * Lives only in the pane rendering a successful service read. The retained state
 * gets an opaque token, never this object or its text until the user taps Edit.
 * Terminal launch availability (including the session limit) is unrelated.
 */
internal class LiveDraft(
    private val draft: EditorDraft,
    private val location: LiveFilesLocation,
    private val snapshot: ReadOnlyGuestFiles.Text,
) {
    private val proof = Any()
    private val state get() = draft.files

    fun present() {
        if (state.isLivePreview(location)) state.draftProof = proof
    }

    fun dismiss() {
        if (state.draftProof === proof) state.draftProof = null
    }

    fun open(): Boolean {
        if (state.draftProof !== proof || !state.isLivePreview(location) || !draft.canStartLiveDraft) return false
        dismiss()
        state.revokeLiveReview()
        state.clearFeedback()
        state.browsingLiveWithDraft = false
        // Native previews reject every link and dot component. Use the exact
        // guest path as the *expected* canonical path; it is not a write grant.
        // In particular, do not join rendered blocks, normalize CRLF, or reread.
        draft.startEditor(location.path, location.path, snapshot.text)
        return true
    }
}

internal val EditorDraft.canStartLiveDraft: Boolean
    get() = path == null && files.running == null && files.form == null && files.picker == null

internal fun EditorDraft.startEditor(target: String, canonical: String, contents: String) {
    files.page = 0
    files.offset = 0
    files.canonical = canonical
    text = contents
    baseline = contents
    path = target
}
