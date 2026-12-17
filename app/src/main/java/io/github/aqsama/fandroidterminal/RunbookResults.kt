// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.runtime.mutableStateMapOf
import io.github.aqsama.fandroidterminal.sessions.NotePreview
import io.github.aqsama.fandroidterminal.sessions.SessionStatus
import io.github.aqsama.fandroidterminal.sessions.TerminalSession

/** Retain a bounded text result only after the owner opts to close the full PTY.
 * This never represents a live file lease. Existing ownership checks continue to
 * use the service roster, even if reaping a completed process takes time. */
internal class HeldResult(
    val session: String, val cell: BookCell, val exit: Int, val text: String, val truncated: Boolean,
) {
    override fun toString() = "HeldResult(redacted)"
}

internal class ResultShelf {
    private val items = mutableStateMapOf<String, HeldResult>()
    val available: Int get() = SESSION_LIMIT - items.size
    operator fun get(id: String): HeldResult? = items[id]
    fun released(): List<HeldResult> = items.values.toList()
    fun remove(value: HeldResult): Boolean = if (items[value.session] === value) {
        items.remove(value.session)
        true
    } else false

    fun place(batch: List<HeldResult>): Boolean {
        val ids = batch.map { it.session }
        if (batch.isEmpty() || batch.size > available || ids.distinct().size != ids.size ||
            ids.any { it in items }) return false
        batch.forEach { items[it.session] = it }
        return true
    }
}

/** A matching, unarchived, exited session with a final preview is necessary, never consent on its own. */
internal fun terminalReceipt(owner: TerminalSession, item: BookCell): HeldResult? {
    if (owner.environmentId != item.guest || owner.mode.needsProvider || owner.archived) return null
    val exit = owner.status.value as? SessionStatus.Exited ?: return null
    val preview: NotePreview = owner.finalNotePreview() ?: return null
    return HeldResult(owner.id, item, exit.code, preview.text.trimEnd('\r', '\n'), preview.truncated)
}

internal data class BookDraft(
    val guest: String, val workspace: String, val recovery: Boolean, val filename: String? = null, val ready: Boolean = false,
    private val identity: Any? = null, val waiting: Int? = null,
) {
    /** Follow the editor instance rather than reopening a now unrelated
     * folder or issuing a deferred save when a session finally closes. */
    fun prepare(draft: EditorDraft): Boolean {
        if (identity !== draft.files.editorIdentity) return false
        if (!recovery && !draft.dirty) return false
        if (draft.files.running != null || draft.files.androidCopy != null) return false
        draft.files.browsingLiveWithDraft = false
        return true
    }
    override fun toString() = "BookDraft(redacted)"
}
