// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import io.github.aqsama.fandroidterminal.runtime.linux.ReadOnlyGuestFiles

/** Consent is bound to one already-visible app editor. No terminal input is ever
 * generated. Neither a draft nor a filename becomes executable shell syntax. */
internal class DraftHandoff private constructor(
    private val source: LiveDraftCopySource,
    val baseline: String,
    val start: Int,
    val removed: Int,
    val replacement: String?,
) {
    val path get() = source.path
    val original: String? = replacement?.let {
        baseline.split('\n').subList(start - 1, start - 1 + removed).joinToString("\n")
    }
    override fun toString() = "DraftHandoff(redacted)"

    fun matches(draft: EditorDraft): Boolean = source.matches(draft) && draft.baseline == baseline &&
        draft.dirty && draft.files.run {
            !conflict && form == null && running == null && review == null &&
                androidCopy == null && !browsingLiveWithDraft && picker == null && canonical == path
        }

    /** Deliberately separate from Open editor. Clipboard use requires a named
     * action on the exact text. There is no paste, Enter or write on launch. */
    fun copySelection(context: Context): Boolean {
        val text = replacement ?: return false
        return try {
            val clip = ClipData.newPlainText(context.getString(R.string.courier_clip), text)
            clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
            true
        } catch (_: Exception) { false }
    }

    companion object {
        fun offer(draft: EditorDraft): DraftHandoff? {
            val path = draft.path ?: return null
            if (!draft.dirty || InputReview.guestArgument(path) == null ||
                draftDisplayPath(path) != path ||
                draft.baseline.length > ReadOnlyGuestFiles.TEXT_LIMIT ||
                draft.baseline.toByteArray().size > ReadOnlyGuestFiles.TEXT_LIMIT) return null
            // One small, contiguous change only. Do not offer to copy unrelated
            // unchanged lines between separate edits or hidden controls.
            val old = draft.baseline
            val new = draft.text
            val source = LiveDraftCopySource(draft.files.editorIdentity, path, new)
            fun simple() = DraftHandoff(source, old, 1, 0, null).takeIf { it.matches(draft) }
            if (new.length > ReadOnlyGuestFiles.TEXT_LIMIT || new == old ||
                '\r' in old || '\r' in new || new.count { it == '\n' } > 2000 ||
                old.count { it == '\n' } > 2000) return simple()
            val base = old.split('\n')
            val changed = new.split('\n')
            var prefix = 0
            while (prefix < minOf(base.size, changed.size) && base[prefix] == changed[prefix]) prefix++
            var end = base.size
            var next = changed.size
            while (end > prefix && next > prefix && base[end - 1] == changed[next - 1]) { end--; next-- }
            if (next - prefix !in 1..12 || end - prefix !in 1..12) return simple()
            val lines = changed.subList(prefix, next)
            val prior = base.subList(prefix, end)
            if (prior.sumOf { it.length + 1 } > 1024 || prior.any { draftDisplayPath(it) != it } ||
                lines.any { it in prior }) return simple()
            val text = lines.joinToString("\n")
            if (text.isBlank() || text.length > 1024 || lines.any { draftDisplayPath(it) != it }) return simple()
            return DraftHandoff(source, old, prefix + 1, end - prefix, text).takeIf { it.matches(draft) }
        }
    }
}

@Composable
internal fun DraftHandoffPanel(
    guest: String, handoff: DraftHandoff, editor: LiveGuestEditor,
    copy: () -> Boolean,
) {
    var feedback by remember(handoff) { mutableStateOf<Int?>(null) }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.courier_program, ltr(editor.display), guest),
            style = MaterialTheme.typography.titleSmall)
        Text(handoff.path, style = MaterialTheme.typography.bodySmall.copy(
            fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
        Text(stringResource(R.string.live_context_editor_mode), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.courier_policy))
        handoff.replacement?.let { replacement ->
            val from = handoff.start
            val through = from + handoff.removed - 1
            Text(if (from == through) stringResource(R.string.courier_line, from)
                else stringResource(R.string.courier_lines, from, through), style = MaterialTheme.typography.labelLarge)
            val code = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr)
            Column(Modifier.fillMaxWidth()) {
                Surface(color = colors.errorContainer, shape = MaterialTheme.shapes.small) {
                    Text(requireNotNull(handoff.original).prependIndent("− "),
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp), style = code)
                }
                Spacer(Modifier.height(2.dp))
                Surface(color = colors.tertiaryContainer, shape = MaterialTheme.shapes.small) {
                    Text(replacement.prependIndent("+ "), Modifier.fillMaxWidth().padding(
                        horizontal = 12.dp, vertical = 7.dp), style = code)
                }
            }
            Text(stringResource(R.string.courier_privacy), style = MaterialTheme.typography.bodySmall)
            FilledTonalButton(onClick = { feedback = if (copy()) R.string.courier_copied else R.string.book_copy_error }) {
                Icon(painterResource(R.drawable.ic_copy), null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.courier_copy))
            }
            feedback?.let { Text(stringResource(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        }
        Text(stringResource(if (editor == LiveGuestEditor.Nano) R.string.live_draft_nano else R.string.live_draft_vi),
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
}
