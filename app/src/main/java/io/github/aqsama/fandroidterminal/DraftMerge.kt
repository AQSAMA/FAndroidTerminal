// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.runtime.*

internal enum class DraftSide { Local, Linux }

/** Never put file contents in data class diagnostics, a Bundle or a navigation route. */
internal class MergeLine(val number: Int, val base: String, val local: String, val linux: String) {
    val changed = base != local || base != linux
    val automatic = when {
        local == linux || linux == base -> local
        local == base -> linux
        else -> null
    }
}

internal class DraftMergePreview(val text: String, val changes: List<IntRange>) {
    val bytes = text.toByteArray().size
}

/** One in-memory session per immutable three-way comparison. Refresh replaces the session.
 * No edit script: offer positional choices only for bounded, unambiguously aligned lines. */
internal class DraftMerge private constructor(
    private val lines: List<MergeLine>, private val separator: String, private val trailing: String,
) {
    val conflicts = lines.filter { it.automatic == null }
    private val choices = mutableStateMapOf<MergeLine, DraftSide>()
    var step by mutableIntStateOf(-1)
        private set
    var preview by mutableStateOf<DraftMergePreview?>(null)
        private set
    val current get() = conflicts.getOrNull(step)
    val selected get() = current?.let { choices[it] }

    fun begin() {
        if (step < 0) advance()
    }

    fun choose(side: DraftSide) {
        current?.let { choices[it] = side }
    }

    fun advance() {
        if (preview != null || step >= 0 && selected == null) return
        step++
        if (step == conflicts.size) {
            val changes = mutableListOf<IntRange>()
            val text = buildString {
                for (line in lines) {
                    if (line.number > 1) append(separator)
                    val value = line.automatic ?: when (choices.getValue(line)) {
                        DraftSide.Local -> line.local
                        DraftSide.Linux -> line.linux
                    }
                    if (value != line.linux) changes += length until length + value.length
                    append(value)
                }
                append(trailing)
            }
            preview = DraftMergePreview(text, changes)
        }
    }

    fun back() {
        if (step < 0) return
        preview = null
        step--
    }

    fun cancel() {
        preview = null
        step = -1
        choices.clear()
    }

    companion object {
        // Bound even the longest possible result, not just each input. The entire proposal
        // must fit in one scrollable preview with no truncation or reconstructed page seams.
        private const val MAX_CHARS = 4096
        private const val MAX_LINES = 96

        fun create(base: String, local: String, linux: String): DraftMerge? {
            if (maxOf(base.length, local.length, linux.length) > MAX_CHARS ||
                base == local || base == linux || local == linux) return null
            val separator = if ("\r\n" in base) "\r\n" else "\n"
            val trailing = if (base.endsWith(separator)) separator else ""
            fun split(text: String): List<String>? {
                if (text.endsWith(separator) != trailing.isNotEmpty() || !Charsets.UTF_8.newEncoder().canEncode(text)) return null
                val rows = text.removeSuffix(trailing).split(separator, limit = MAX_LINES + 1)
                if (rows.size > MAX_LINES || rows.any { row ->
                    row.length > 256 || row.codePoints().anyMatch { point ->
                        point != '\t'.code && when (Character.getType(point).toByte()) {
                            Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR,
                            Character.PARAGRAPH_SEPARATOR, Character.SURROGATE -> true
                            else -> false
                        }
                    }
                }) return null
                return rows
            }
            val original = split(base) ?: return null
            val edited = split(local) ?: return null
            val observed = split(linux) ?: return null
            if (original.size != edited.size || original.size != observed.size) return null

            // An insertion and a deletion can cancel in the line count. Refuse moves,
            // duplicate changed rows or blank replacements rather than guessing a match.
            val positions = mutableMapOf<String, MergeLine>()
            val rows = original.indices.map { i ->
                val line = MergeLine(i + 1, original[i], edited[i], observed[i])
                val versions = setOf(line.base, line.local, line.linux)
                val keys = versions.map { it.trim() }.toSet()
                // Do not ask the user to choose between visually identical lines.
                if (line.changed && ("" in keys || keys.size != versions.size)) return null
                for (key in keys) {
                    val previous = positions.putIfAbsent(key, line)
                    if (previous != null && (line.changed || previous.changed)) return null
                }
                line
            }
            val chars = rows.sumOf { maxOf(it.base.length, it.local.length, it.linux.length) } +
                (rows.size - 1) * separator.length + trailing.length
            if (chars > MAX_CHARS) return null
            return DraftMerge(rows, separator, trailing)
        }
    }
}

private val GuestFilesState.canChangeDraft get() = running == null && form == null && details == null &&
    picker == null && androidCopy == null && !browsingLiveWithDraft && canonical != null

/** This only rebases the editor. GuestFiles.saveDraft still reads and checks the canonical
 * file against this exact Linux snapshot, under the normal exclusive service admission. */
internal fun DraftReview.useMerge(draft: EditorDraft, shown: DraftMergePreview): Boolean {
    val state = draft.files
    if (state.review !== this || merge?.preview !== shown || !source.matches(draft) ||
        !state.canChangeDraft || !state.conflict || state.problem != null || shown.text == latest.text) return false
    val page = state.page
    val offset = state.offset
    draft.baseline = latest.text
    draft.text = shown.text
    state.page = 0
    state.offset = 0
    state.review = null
    state.conflict = false
    state.androidCopyFeedback = null
    state.clearFeedback()
    state.mergeUndo = DraftMergeUndo(source, DraftSnapshot(draft), page, offset)
    draft.recovery?.changed(draft)
    return true
}

/** Holds the old draft only until another edit, successful save or editor replacement. */
internal class DraftMergeUndo(
    private val before: DraftSnapshot, private val after: DraftSnapshot, private val page: Int, private val offset: Int,
) {
    fun available(draft: EditorDraft) = draft.files.mergeUndo === this && after.matches(draft) && draft.files.review == null

    fun restore(draft: EditorDraft): Boolean {
        val state = draft.files
        if (!available(draft) || !state.canChangeDraft) return false
        state.mergeUndo = null
        draft.baseline = before.original
        draft.text = before.local
        state.page = page
        state.offset = offset
        state.conflict = true
        state.androidCopyFeedback = null
        state.clearFeedback()
        draft.recovery?.changed(draft)
        return true
    }
}
