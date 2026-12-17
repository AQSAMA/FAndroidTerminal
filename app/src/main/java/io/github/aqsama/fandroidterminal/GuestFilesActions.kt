// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.linux.GuestFiles
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes

internal const val MAX_DRAFT_BYTES = 1024 * 1024

internal fun childPath(directory: String, name: String) = directory.trimEnd('/') + "/" + name
internal fun guestParent(path: String) = path.trimEnd('/').substringBeforeLast('/', "").ifEmpty { "/" }

internal fun validGuestName(value: String) = value.isNotBlank() && value !in listOf(".", "..") &&
    '/' !in value && value.none(Char::isISOControl) && value.toByteArray().size <= 255

internal fun guestRows(
    entries: List<GuestFiles.Entry>, query: String, showHidden: Boolean, newest: Boolean,
): List<GuestFiles.Entry> {
    val rows = entries.filter { (showHidden || !it.name.startsWith('.')) && it.name.contains(query, true) }
    // GuestFiles already sorts folders first, then by name. Stable ties keep that order.
    return if (newest) rows.sortedWith(compareBy<GuestFiles.Entry> { !it.directory }.thenByDescending { it.modified }) else rows
}

internal class GuestFileChanged : IllegalStateException("File changed. Refresh before replacing it.")

/** Recheck the exact listed row on the guest lease, never follow its final link for a move/delete. */
internal fun GuestFiles.requireRow(path: String, expected: GuestFiles.Entry) {
    val attrs = Files.readAttributes(resolve(path, false), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    if (expected != GuestFiles.Entry(path.substringAfterLast('/'), attrs.isDirectory, attrs.isSymbolicLink,
            attrs.size(), attrs.lastModifiedTime().toMillis())) throw GuestFileChanged()
}

/** The completed patch may have been taken before the project was moved.
 * Do not display a symlink target under the location approved in Runbook. */
internal fun GuestFiles.reviewedListing(directory: String, guarded: Boolean): List<GuestFiles.Entry> {
    if (guarded && observedProjectFolder(directory, canonicalPath(directory)) != directory) throw GuestFileChanged()
    return list(directory)
}

/** A preview supplies no descriptor or inode. On the exclusive fileOperation,
 * reject a missing or retargeted file before reading it, even for a reload. */
internal fun GuestFiles.readDraft(path: String, canonical: String?): String {
    if (canonical == null || canonicalPath(path) != canonical ||
        !Files.isRegularFile(resolve(path), NOFOLLOW_LINKS)) throw GuestFileChanged()
    return read(path)
}

/** Both checks and atomic promotion run in ONE service fileOperation. */
internal fun GuestFiles.saveDraft(path: String, canonical: String?, baseline: String, text: String) {
    if (readDraft(path, canonical) != baseline) throw GuestFileChanged()
    write(path, text.byteInputStream(), overwrite = true, limit = MAX_DRAFT_BYTES.toLong())
}

/** A new name must be absent even when a dangling symlink occupies the slot.
 * Android imports may replace only the regular file explicitly offered for replacement. */
internal fun GuestFiles.putFile(path: String, input: InputStream, replace: Boolean = false) {
    val leaf = resolve(path, false)
    if (Files.isSymbolicLink(leaf)) throw GuestFileChanged()
    write(path, input, overwrite = replace)
}

/** Keep both, even if the source vanished and the requested name aliases its old location.
 * Never require the old file to be readable in order to rescue a draft. */
internal fun GuestFiles.saveDraftCopy(path: String, original: String, canonical: String?, text: String): String {
    require(path.startsWith('/') && path.none(Char::isISOControl) && validGuestName(path.substringAfterLast('/')))
    if (path == original || !Files.notExists(resolve(path, false), NOFOLLOW_LINKS)) throw GuestFileChanged()
    val destination = canonicalPath(path)
    if (destination == canonical || destination == original) throw GuestFileChanged()
    write(path, text.byteInputStream(), limit = MAX_DRAFT_BYTES.toLong())
    return destination
}

// One tall paragraph (including many consecutive newlines) can exceed Compose layout bounds.
// Page the editor only when necessary; keep original line endings and split at scalar boundaries.
internal data class DraftPage(val start: Int, val end: Int) {
    fun slice(text: String) = text.substring(start, end)
    fun replace(text: String, value: String) = text.replaceRange(start, end, value)
}

internal fun draftPages(text: String, maxLines: Int = 120, maxChars: Int = 8192): List<DraftPage> = buildList {
    var start = 0
    var lines = 0
    var index = 0
    while (index < text.length) {
        val c = text[index++]
        if (c == '\r' && text.getOrNull(index) == '\n') index++
        if (c == '\n' || c == '\r') lines++
        if (lines >= maxLines || (index - start >= maxChars && !c.isHighSurrogate())) {
            add(DraftPage(start, index))
            start = index
            lines = 0
        }
    }
    if (start < text.length || isEmpty()) add(DraftPage(start, text.length))
}

/** Adjacent page boundaries are shared positions. Keep the active IME owner
 * if an edit leaves the caret exactly at the start of its current page. */
internal fun caretPage(pages: List<DraftPage>, current: Int, position: Int): Int {
    require(pages.isNotEmpty())
    val page = pages.getOrNull(current)
    if (page != null && position in page.start..page.end) return current
    val candidate = pages.indexOfFirst { position <= it.end }
    return if (candidate >= 0) candidate else pages.lastIndex
}
