// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.UUID

/**
 * One confined, app-only snapshot per service admission. No pathname, fd or GuestFiles
 * handle escapes. A tap on an entry is always an entirely new, checked lookup.
 */
object ReadOnlyGuestFiles {
    sealed interface Snapshot
    data class Entry(val name: String, val directory: Boolean, val bytes: Long)
    data class Directory(
        val entries: List<Entry>,
        val omitted: Boolean = false,
        val limited: Boolean = false,
    ) : Snapshot
    data class Text(val text: String) : Snapshot

    const val TEXT_LIMIT = 64 * 1024

    fun inspect(files: EnvironmentFiles, id: String, path: String, preview: Boolean): Snapshot {
        require(files.directory.name == "environments" && files.directory.isAbsolute)
        require(id.length == 36 && UUID.fromString(id).toString() == id)
        require(path.length in 1..4095 && path.startsWith('/') && path.none(::unsafeCharacter))
        val bytes = try {
            ReadOnlyNative.scan(
                requireNotNull(files.directory.parent).encodeToByteArray(throwOnInvalidSequence = true),
                id.encodeToByteArray(), path.encodeToByteArray(throwOnInvalidSequence = true), preview,
            )
        } catch (error: LinkageError) {
            throw IllegalStateException("Read-only browsing unavailable", error)
        }
        checkNotNull(bytes) { "Cannot safely inspect the live guest path" }
        return if (preview) decodeText(bytes) else decodeDirectory(bytes)
    }

    private fun unsafeCharacter(c: Char) = c.isISOControl() || c in '\u202a'..'\u202e' ||
        c in '\u2066'..'\u2069' || c == '\u200e' || c == '\u200f' || c == '\u061c'

    internal fun decodeText(bytes: ByteArray): Text {
        require(bytes.size <= TEXT_LIMIT)
        val value = bytes.decodeToString(throwOnInvalidSequence = true)
        require(value.none { unsafeCharacter(it) && it != '\t' && it != '\r' && it != '\n' })
        return Text(value)
    }

    /** Header flags, followed by (kind, big-endian size, name length, raw filename) records. */
    internal fun decodeDirectory(bytes: ByteArray): Directory {
        val input = ByteBuffer.wrap(bytes)
        val flags = input.get().toInt()
        var omitted = flags and 1 != 0
        val entries = mutableListOf<Entry>()
        val names = hashSetOf<String>()
        while (input.hasRemaining()) {
            val directory = input.get().toInt() == 1
            val size = input.long
            val raw = ByteArray(input.get().toInt() and 255)
            input.get(raw)
            val name = try {
                raw.decodeToString(throwOnInvalidSequence = true)
            } catch (_: CharacterCodingException) {
                omitted = true
                continue
            }
            if (name.isBlank() || name.any(::unsafeCharacter) || isProotBacking(name)) {
                omitted = true
                continue
            }
            check(names.add(name)) { "Directory changed" }
            entries += Entry(name, directory, size)
        }
        entries.sortWith(compareBy<Entry> { !it.directory }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        return Directory(entries, omitted, flags and 2 != 0)
    }
}

private object ReadOnlyNative {
    init { System.loadLibrary("guest_reader") }
    external fun scan(base: ByteArray, id: ByteArray, path: ByteArray, preview: Boolean): ByteArray?
}
