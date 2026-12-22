// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/** Capture on Main before admission. No content in data-class toString, Bundle or service errors. */
internal class DraftSnapshot(draft: EditorDraft) {
    private val identity = draft.files.editorIdentity
    val path = requireNotNull(draft.path)
    val canonical = draft.files.canonical
    val local = draft.text
    val original = draft.baseline

    fun matches(draft: EditorDraft) = identity === draft.files.editorIdentity && path == draft.path &&
        canonical == draft.files.canonical && local == draft.text && original == draft.baseline

    /** Completion of an admitted read. A changed file replaces the comparison, never the edits.
     * In particular a confirmation cannot survive an intervening refresh or same-path reopen. */
    fun finishRead(draft: EditorDraft, result: DraftReview, reload: Boolean, shown: DraftReview?): Boolean {
        val state = draft.files
        if (result.source !== this || !matches(draft) || state.review !== shown || state.form != null ||
            state.androidCopy != null || (shown != null && !shown.source.matches(draft))) return false
        if (reload && (shown?.latest?.text == result.latest.text || shown == null && !draft.dirty && !state.conflict)) {
            draft.recovery?.forget()
            draft.startEditor(path, requireNotNull(canonical), result.latest.text)
            return true
        }
        state.review = result
        state.conflict = result.latest.text != original
        return false
    }

    fun finishKeepBoth(draft: EditorDraft, destination: String, resolved: String) {
        if (!matches(draft)) return
        draft.recovery?.forget()
        draft.directory = guestParent(destination)
        draft.startEditor(destination, resolved, local)
    }
}

/** Page indices are parallel reading positions, not a line alignment or a merge algorithm.
 * Bound both the work and the rendered paragraphs even for 1 MiB of blank lines. */
internal class ReviewVersion(val text: String) {
    val bytes = text.toByteArray().size
    val pages = draftPages(text, maxLines = 32, maxChars = 768)

    fun part(index: Int) = pages.getOrNull(index)?.slice(text)

    fun samePage(other: ReviewVersion, index: Int): Boolean {
        val left = pages.getOrNull(index)
        val right = other.pages.getOrNull(index)
        if (left == null || right == null) return left == right
        val count = left.end - left.start
        return count == right.end - right.start && text.regionMatches(left.start, other.text, right.start, count)
    }
}

/** Built on the file worker; retained only as long as this comparison is open. */
internal class DraftReview(val source: DraftSnapshot, contents: String, val checkedAt: Long = System.currentTimeMillis()) {
    constructor(draft: EditorDraft, contents: String, checkedAt: Long = System.currentTimeMillis()) :
        this(DraftSnapshot(draft), contents, checkedAt)

    val local = ReviewVersion(source.local)
    val original = ReviewVersion(source.original)
    val latest = ReviewVersion(contents)
    val merge = DraftMerge.create(source.original, source.local, contents)
    val count = maxOf(local.pages.size, original.pages.size, latest.pages.size)
    private fun differs(index: Int) = !local.samePage(original, index) || !latest.samePage(original, index)
    val differences = (0 until count).filter(::differs)
    var page by mutableIntStateOf(differences.firstOrNull() ?: 0)
}
