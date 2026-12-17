// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DraftVaultTest {
    @get:Rule val temp = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private val guest = "private-guest"
    private val draft = RecoveryText("/work/ملف.txt", "private baseline\r\n", "my draft 😀\r\n")
    private val base get() = temp.root.toPath()
    private val dir get() = base.resolve("drafts")
    private fun reopen() = DraftVault({ base }) { key }
    private val vault = reopen()
    private fun record(): Path = Files.newDirectoryStream(dir).use { it.single() }

    @Test fun unreadableCopyTimeRequiresNoKeyOrSidecarAndNeverFollowsLinks() {
        val locked = DraftVault({ base }) { throw AssertionError("A timestamp cannot require the key") }
        assertNull(locked.modifiedAt(guest))
        assertFalse(Files.exists(dir))
        vault.put(guest, draft)
        val file = record()
        Files.write(file, byteArrayOf(1)) // Not a decryptable record.
        Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(1797451200000L))
        assertEquals(1797451200000L, locked.modifiedAt(guest))
        assertNull(locked.modifiedAt("other"))
        assertEquals(file, record())
        val real = Files.move(file, base.resolve("different-record"))
        Files.createSymbolicLink(file, real)
        assertNull(locked.modifiedAt(guest))
        assertTrue(locked.exists(guest))
        assertTrue(Files.isSymbolicLink(file))
        assertArrayEquals(byteArrayOf(1), Files.readAllBytes(real))
    }

    @Test fun roundTripUsesOneOpaqueRandomizedRecordAndPreservesText() {
        assertNull(vault.read(guest))
        assertFalse(vault.exists(guest))
        assertFalse(Files.exists(dir))
        vault.put(guest, draft)
        val file = record()
        assertTrue(file.fileName.toString().matches(Regex("[0-9a-f]{64}")))
        val first = Files.readAllBytes(file)
        for (field in listOf(guest, draft.path, draft.original, draft.edited)) {
            assertFalse(first.decodeToString().contains(field))
        }
        assertEquals(draft, reopen().read(guest))
        vault.put(guest, draft)
        assertEquals(file, record())
        assertFalse(first.contentEquals(Files.readAllBytes(file)))
        val emptyEdit = draft.copy(edited = "")
        vault.put(guest, emptyEdit)
        assertEquals(emptyEdit, vault.read(guest))
        assertNull(vault.read("other"))
        vault.put("other", draft)
        vault.clear(guest)
        assertFalse(vault.exists(guest))
        assertEquals(draft, vault.read("other"))
    }

    private fun rejectReplacement(file: Path, store: DraftVault = vault) {
        val before = Files.readAllBytes(file)
        assertTrue(store.exists(guest))
        assertThrows(Exception::class.java) { store.read(guest) }
        assertThrows(Exception::class.java) { store.put(guest, draft) }
        assertArrayEquals(before, Files.readAllBytes(file))
    }

    @Test fun wrongGuestTamperingAndTruncationRequireExplicitDiscard() {
        vault.put("other", draft)
        val other = record()
        vault.put(guest, draft)
        val file = Files.newDirectoryStream(dir).use { it.single { path -> path != other } }
        val damaged = Files.readAllBytes(file)
        Files.write(file, Files.readAllBytes(other))
        rejectReplacement(file)
        damaged[damaged.lastIndex] = damaged.last().inc()
        Files.write(file, damaged)
        rejectReplacement(file)
        Files.write(file, damaged.copyOf(3))
        rejectReplacement(file)
        vault.clear(guest)
        assertNull(vault.read(guest))
        assertEquals(draft, vault.read("other"))
    }

    @Test fun absenceAndDiscardDoNotNeedAKeyAndLossDoesNotTriggerRegeneration() {
        val requests = mutableListOf<Boolean>()
        val locked = DraftVault({ base }) { create -> requests.add(create); error("Unavailable") }
        assertNull(locked.read(guest))
        locked.clear(guest)
        vault.put(guest, draft)
        rejectReplacement(record(), locked)
        locked.clear(guest)
        assertFalse(locked.exists(guest))
        assertEquals(listOf(false, false), requests)
    }

    @Test fun onlyCommittedDataIsReadAndStagingFailureKeepsItIntact() {
        vault.put(guest, draft)
        val file = record()
        val partial = file.resolveSibling(file.fileName.toString() + ".partial")
        Files.createSymbolicLink(partial, file)
        assertThrows(Exception::class.java) { vault.put(guest, draft.copy(edited = "new")) }
        assertEquals(draft, reopen().read(guest))
        Files.delete(partial)
        Files.write(partial, byteArrayOf(1))
        vault.put(guest, draft.copy(edited = "new"))
        assertFalse(Files.exists(partial))
        assertEquals("new", reopen().read(guest)?.edited)
        Files.move(file, partial)
        assertFalse(reopen().exists(guest))
        assertFalse(Files.exists(partial))
        vault.put(guest, draft)
        Files.move(file, partial)
        assertNull(vault.read(guest))
        assertFalse(Files.exists(partial))
        vault.clear(guest)
        assertFalse(Files.exists(partial))
    }

    @Test fun boundsUseUtf8BytesForBothFieldsAndRejectUnsafePathsAndText() {
        val max = "😀".repeat(MAX_DRAFT_BYTES / 4)
        val large = draft.copy(original = max, edited = "x".repeat(MAX_DRAFT_BYTES))
        vault.put(guest, large)
        assertEquals(large, vault.read(guest))
        for (path in listOf("", "/", "a", "/a/", "/a/./b", "/a//b", "/../a", "/a\nb", "/\uD800",
                "/" + "é".repeat(128), ("/" + "é".repeat(127)).repeat(17))) {
            assertThrows(Exception::class.java) { vault.put(guest, draft.copy(path = path)) }
        }
        for (invalid in listOf(max + "a", "\u0000", "\uDC00")) {
            assertThrows(Exception::class.java) { vault.put(guest, draft.copy(original = invalid)) }
            assertThrows(Exception::class.java) { vault.put(guest, draft.copy(edited = invalid)) }
        }
        assertEquals(large, vault.read(guest))
    }

    @Test fun evenAuthenticatedRecordsMustHaveValidLengthsPathAndExactUtf8() {
        vault.put(guest, draft)
        val file = record()
        fun payload(path: String, value: ByteArray = byteArrayOf()): ByteArray {
            val name = path.toByteArray()
            return ByteBuffer.allocate(12 + name.size + value.size)
                .putInt(name.size).put(name).putInt(0).putInt(value.size).put(value).array()
        }
        for (invalid in listOf(payload("/../x"), payload("/x", byteArrayOf(0)), payload("/x", byteArrayOf(-1)),
                payload("/x") + 1.toByte(), ByteBuffer.wrap(payload("/x")).putInt(Int.MAX_VALUE).array())) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD("FAndroidTerminal:draft:1\u0000$guest".toByteArray())
            Files.write(file, cipher.iv + cipher.doFinal(invalid))
            rejectReplacement(file)
        }
    }

    @Test fun hugeRecordsAndUnsafeLinksCannotBeReadOrReplaced() {
        vault.put(guest, draft)
        val file = record()
        RandomAccessFile(file.toFile(), "rw").use { it.setLength(1L shl 33) }
        assertTrue(vault.exists(guest))
        assertThrows(Exception::class.java) { vault.read(guest) }
        assertThrows(Exception::class.java) { vault.put(guest, draft) }
        assertEquals(1L shl 33, Files.size(file))
        vault.clear(guest)
        val target = base.resolve("missing")
        Files.createSymbolicLink(file, target)
        assertTrue(vault.exists(guest))
        Files.write(target, byteArrayOf(42))
        rejectReplacement(file)
        assertThrows(Exception::class.java) { vault.clear(guest) }
        assertArrayEquals(byteArrayOf(42), Files.readAllBytes(target))
        Files.delete(file)
        Files.delete(dir)
        Files.createSymbolicLink(dir, base.resolve("missing-dir"))
        assertThrows(Exception::class.java) { vault.exists(guest) }
        assertThrows(Exception::class.java) { vault.read(guest) }
        assertThrows(Exception::class.java) { vault.put(guest, draft) }
        assertThrows(Exception::class.java) { vault.clear(guest) }
    }

    @Test fun separateInstancesSerializeReadersWritersAndDiscard() {
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(4)
        try {
            val jobs = (0..3).map { index ->
                pool.submit {
                    val store = reopen()
                    start.await()
                    repeat(12) {
                        when (index) {
                            0 -> store.clear(guest)
                            1 -> store.read(guest)?.let { item -> assertEquals(draft, item) }
                            else -> store.put(guest, draft)
                        }
                    }
                }
            }
            start.countDown()
            jobs.forEach { it.get(20, TimeUnit.SECONDS) }
            vault.clear(guest)
            assertTrue(Files.newDirectoryStream(dir).use { it.none() })
        } finally {
            pool.shutdownNow()
        }
    }
}
