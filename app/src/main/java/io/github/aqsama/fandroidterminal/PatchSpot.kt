// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.aqsama.fandroidterminal.runtime.linux.GuestFiles
import java.security.MessageDigest

/**
 * Advisory text, never a path, command, read grant or pending action. A hint
 * can only offer an existing direct child from a fresh Files listing. Opening
 * still requires explicit file consent, a read lease and a matching source line.
 */
internal class PatchSpot private constructor(
    val folder: String, val name: String, val line: Int, private val fingerprint: ByteArray,
) {
    override fun toString() = "PatchSpot(redacted)"

    fun matches(directory: String, row: GuestFiles.Entry): Boolean =
        directory == folder && row.name == name && !row.link && !row.directory

    /** Called inside one exclusive Files lease. A path can only come from an
     * observed direct child of the exact project, never from the patch itself. */
    fun readFrom(files: GuestFiles, selected: GuestFiles.Entry? = null): PatchLanding? {
        if (observedProjectFolder(folder, files.canonicalPath(folder)) != folder) return null
        val row = files.list(folder).singleOrNull { matches(folder, it) } ?: return null
        if (selected != null && selected != row) return null
        val path = childPath(folder, row.name)
        files.requireRow(path, row)
        val source = files.readDraft(path, path)
        val (page, offset) = locate(source) ?: return null
        return PatchLanding(path, source, page, offset)
    }

    /** Verify the line we will land on, including CRLF and multibyte text.
     * We compare only the landing line; saving still performs a full conflict check. */
    fun locate(source: String): Pair<Int, Int>? {
        var start = 0
        repeat(line - 1) {
            val at = source.indexOf('\n', start)
            if (at < 0) return null
            start = at + 1
        }
        val end = source.indexOf('\n', start).let { if (it == -1) source.length else it }
        // Git counts LF; the editor also treats lone CR as a line break.
        // Never send the reader to a different visible line from the one advertised.
        for (i in 0 until end) {
            if (source[i] == '\r' && source.getOrNull(i + 1) != '\n') return null
        }
        val current = source.substring(start, end).removeSuffix("\r")
        if (!fingerprint.contentEquals(digest(current))) return null
        val pages = draftPages(source)
        val index = pages.indexOfLast { it.start <= start }
        return index to (start - pages[index].start)
    }

    companion object {
        private val simple = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,95}")
        private val hunk = Regex("@@ -[0-9]{1,7}(?:,[0-9]{1,7})? \\+([0-9]{1,7})(?:,[0-9]{1,7})? @@.*")
        private fun digest(line: String) = MessageDigest.getInstance("SHA-256").digest(line.toByteArray())

        fun from(cell: BookCell, text: String): PatchSpot? {
            if (cell.command != PATCH_CELL || !cell.directCheck() || text.length > 12 * 1024) return null
            val folder = cell.directory ?: "/root"
            val lines = text.lineSequence().iterator()
            if (!lines.hasNext()) return null
            val first = lines.next()
            val name = first.removePrefix("diff --git a/").substringBefore(' ')
            if (!simple.matches(name) || first != "diff --git a/$name b/$name") return null
            var row = lines.nextOrNull()
            if (row?.startsWith("index ") == true) row = lines.nextOrNull()
            if (row != "--- a/$name" || lines.nextOrNull() != "+++ b/$name") return null
            val firstHunk = hunk.matchEntire(lines.nextOrNull() ?: return null) ?: return null
            var position = firstHunk.groupValues[1].toIntOrNull() ?: return null
            while (lines.hasNext() && position in 1..1_048_576) {
                val value = lines.next()
                when (value.firstOrNull()) {
                    ' ' -> position++
                    '-' -> Unit
                    '+' -> {
                        val added = value.drop(1)
                        if (added.isNotBlank()) return PatchSpot(folder, name, position, digest(added))
                        position++
                    }
                    else -> return null
                }
            }
            return null
        }

        private fun Iterator<String>.nextOrNull() = if (hasNext()) next() else null
    }
}

internal class PatchLanding(val path: String, val source: String, val page: Int, val offset: Int) {
    override fun toString() = "PatchLanding(redacted)"
}

/** Styling preserves byte-for-byte display text and its patch prefixes. */
internal fun patchText(text: String, colors: ColorScheme) = buildAnnotatedString {
    append(text)
    var index = 0
    var body = false
    for (line in text.split('\n')) {
        if (line.startsWith("diff --git ")) body = false
        if (line.startsWith("@@ ")) body = true
        val ink = when {
            line.startsWith("@@ ") -> SpanStyle(color = colors.primary, fontWeight = FontWeight.Bold)
            body && line.startsWith('+') -> SpanStyle(color = colors.onTertiaryContainer, background = colors.tertiaryContainer)
            body && line.startsWith('-') -> SpanStyle(color = colors.onErrorContainer, background = colors.errorContainer)
            !body -> SpanStyle(color = colors.onSurfaceVariant)
            else -> null
        }
        if (ink != null && line.isNotEmpty()) addStyle(ink, index, index + line.length)
        index += line.length + 1
    }
}

@Composable
internal fun PatchShortcut(spot: PatchSpot, open: () -> Unit, clear: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = MaterialTheme.shapes.medium,
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(open, Modifier.weight(1f), colors = ButtonDefaults.textButtonColors(
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer)) {
                Icon(painterResource(R.drawable.ic_edit), null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.patch_open_line, ltr(spot.name), spot.line))
            }
            IconButton(clear) {
                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.studio_clear_return))
            }
        }
    }
}
