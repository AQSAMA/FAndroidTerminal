// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecipeLibraryTest {
    @get:Rule val temp = TemporaryFolder()
    private val base get() = temp.root.toPath()
    private fun reopen() = RecipeLibrary { base }
    private fun id() = UUID.randomUUID().toString()
    private val android = Recipe(id(), "Status", null, null, "pwd")
    private val linux = Recipe(id(), "فحص", id(), "/عمل/one 'two'; three", "printf '%s' 'hello 😀'")

    @Test fun explicitSavesRoundTripLiterallyAndOnlyExactRemovalIsAllowed() {
        val store = reopen()
        assertTrue(store.read().isEmpty())
        assertTrue(Files.newDirectoryStream(base).use { it.none() })
        val first = store.save(android.copy(title = " Status "))
        val both = listOf(linux, android)
        assertEquals(both, store.save(linux))
        assertEquals(listOf(android), first)
        val file = Files.newDirectoryStream(base).use { it.single() }
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
        assertFalse(linux.toString().contains(linux.command))
        assertThrows(IllegalArgumentException::class.java) { store.save(linux.copy(command = "pwd")) }
        assertThrows(IllegalArgumentException::class.java) { store.remove(linux.copy(directory = "/")) }
        assertEquals(both, reopen().read())
        assertEquals(first, reopen().remove(linux))
        assertThrows(IllegalArgumentException::class.java) { store.remove(linux) }
        assertTrue(store.remove(android).isEmpty())
        assertTrue(reopen().read().isEmpty())
    }

    @Test fun invalidIdentityContextTextOrUtf8SizeCannotReplaceTheRecord() {
        val store = reopen()
        val first = store.save(android)
        val invalid = listOf(
            linux.copy(id = "1-2-3-4-5"), linux.copy(guest = "../guest"), linux.copy(guest = null),
            linux.copy(directory = "tmp"), linux.copy(directory = "/a/../b"), linux.copy(directory = "/a\nb"),
            linux.copy(directory = "/\uD800"), linux.copy(title = "a\u202eb"),
            linux.copy(directory = "/" + "é".repeat(2048)), linux.copy(title = " "), linux.copy(title = "a\nb"),
            linux.copy(title = "a\u2028b"), linux.copy(title = "x".repeat(61)), linux.copy(title = "\uD800"),
            linux.copy(command = ""), linux.copy(command = "pwd\u0000"), linux.copy(command = "é".repeat(2049)),
        )
        for (item in invalid) assertThrows(Exception::class.java) { store.save(item) }
        assertEquals(first, reopen().read())
        val defaults = linux.copy(directory = null)
        assertEquals(listOf(defaults, android), store.save(defaults))
    }

    @Test fun concurrentWritersDoNotLoseSavesOrEvictAtCapacity() {
        val rows = List(32) { android.copy(id = id()) }
        val pool = Executors.newFixedThreadPool(4)
        try {
            val jobs = rows.map { row -> pool.submit { reopen().save(row) } }
            jobs.forEach { it.get(20, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
        val store = reopen()
        assertEquals(rows.toSet(), store.read().toSet())
        assertThrows(IllegalArgumentException::class.java) { store.save(linux) }
        assertEquals(rows.toSet(), reopen().read().toSet())
        store.remove(rows.first())
        assertEquals(32, store.save(linux).size)
    }

    @Test fun corruptedOversizedAndLinkedRecordsFailClosed() {
        val store = reopen()
        store.save(android)
        val file = Files.newDirectoryStream(base).use { it.single() }
        val original = Files.readAllBytes(file)
        fun reject() {
            assertThrows(Exception::class.java) { store.read() }
            assertThrows(Exception::class.java) { store.save(linux) }
            assertThrows(Exception::class.java) { store.remove(android) }
        }
        fun damage(bytes: ByteArray) {
            Files.write(file, bytes)
            reject()
            assertArrayEquals(bytes, Files.readAllBytes(file))
        }
        damage(original.copyOf(original.size - 1))
        damage(original + 0.toByte())
        damage(original.clone().apply { this[lastIndex - 4] = 'x'.code.toByte() })
        // Even a correct checksum cannot authorize a malformed identity.
        val invalid = original.clone()
        invalid[10] = 'z'.code.toByte()
        val crc = CRC32().apply { update(invalid, 0, invalid.size - 4) }
        ByteBuffer.wrap(invalid).putInt(invalid.size - 4, crc.value.toInt())
        damage(invalid)
        RandomAccessFile(file.toFile(), "rw").use { it.setLength(1L shl 32) }
        reject()
        assertEquals(1L shl 32, Files.size(file))
        Files.delete(file)
        val target = Files.write(base.resolve("elsewhere"), original)
        Files.createSymbolicLink(file, target)
        reject()
        assertTrue(Files.isSymbolicLink(file))
        assertArrayEquals(original, Files.readAllBytes(target))
    }

    @Test fun failedStagingPreservesCommittedDataAndInterruptedWritesAreNeverLoaded() {
        val store = reopen()
        val first = store.save(android)
        val file = Files.newDirectoryStream(base).use { it.single() }
        val temp = file.resolveSibling("runbook.partial")
        Files.createSymbolicLink(temp, file)
        assertThrows(Exception::class.java) { store.save(linux) }
        assertEquals(first, reopen().read())
        Files.delete(temp)
        Files.write(temp, byteArrayOf(1))
        assertEquals(first, reopen().read())
        assertEquals(listOf(linux, android), store.save(linux))
        assertFalse(Files.exists(temp))
    }
}
