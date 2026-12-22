// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.charset.CharacterCodingException
import org.junit.Assert.*
import org.junit.Test

class ReadOnlyGuestFilesTest {
    @Test fun textIsStrictBoundedUtf8NotTerminalOutput() {
        val sample = "📓\tملاحظات\r\nabc"
        assertEquals(sample, ReadOnlyGuestFiles.decodeText(sample.encodeToByteArray()).text)
        listOf("binary\u0000", "shell\u001b[2J", "abc\u202Etxt").forEach {
            assertThrows(IllegalArgumentException::class.java) { ReadOnlyGuestFiles.decodeText(it.encodeToByteArray()) }
        }
        assertThrows(CharacterCodingException::class.java) { ReadOnlyGuestFiles.decodeText(byteArrayOf(-1)) }
        assertThrows(IllegalArgumentException::class.java) {
            ReadOnlyGuestFiles.decodeText(ByteArray(ReadOnlyGuestFiles.TEXT_LIMIT + 1) { 65 })
        }
    }

    @Test fun nativeRowsRemainDistinctAndInvalidNamesNeverBecomeClickable() {
        val output = ByteArrayOutputStream()
        val stream = DataOutputStream(output)
        fun row(name: String, folder: Boolean = false) {
            val bytes = name.encodeToByteArray()
            stream.writeBoolean(folder)
            stream.writeLong(if (folder) 0L else 44L)
            stream.writeByte(bytes.size)
            stream.write(bytes)
        }
        stream.writeByte(2) // truncated
        row("📓.txt")
        row("src", true)
        row("ملاحظات")
        row("\u202Eexe")
        row(".proot.l2s.file")
        stream.writeBoolean(false)
        stream.writeLong(0)
        stream.writeByte(1)
        stream.writeByte(255)
        val listing = ReadOnlyGuestFiles.decodeDirectory(output.toByteArray())
        assertTrue(listing.limited && listing.omitted)
        assertEquals(3, listing.entries.size)
        assertEquals(ReadOnlyGuestFiles.Entry("src", true, 0L), listing.entries.first())
        assertTrue(listing.entries.contains(ReadOnlyGuestFiles.Entry("📓.txt", false, 44L)))
        assertTrue(listing.entries.contains(ReadOnlyGuestFiles.Entry("ملاحظات", false, 44L)))
        row("src", true)
        assertThrows(IllegalStateException::class.java) { ReadOnlyGuestFiles.decodeDirectory(output.toByteArray()) }
    }
}
