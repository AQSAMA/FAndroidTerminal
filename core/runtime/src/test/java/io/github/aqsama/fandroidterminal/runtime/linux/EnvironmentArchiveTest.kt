// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EnvironmentArchiveTest {
    @get:Rule val temp = TemporaryFolder()

    /** Deliberately independent of the shipping writer, which only produces version 3. */
    private fun archive(version: Int, entries: DataOutputStream.() -> Unit = {}): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeUTF("FANDROID-BACKUP-$version")
            if (version >= 2) {
                out.writeUTF("alpine")
                out.writeUTF("3.22.8")
            }
            out.writeUTF("Legacy")
            out.writeUTF("9.9.9.9")
            out.writeBoolean(false)
            out.writeUTF("/home")
            out.writeUTF("/bin/sh")
            out.writeUTF("EDITOR=vi")
            if (version == 3) {
                out.writeUTF("Complete")
                out.writeUTF("curl\npython3")
                out.writeBoolean(true)
                out.writeBoolean(true)
            }
            out.writeByte(1)
            out.writeUTF(".fandroid-ready")
            out.writeInt(3)
            out.writeLong(0)
            out.entries()
            out.writeByte(0)
        }
        return bytes.toByteArray()
    }

    @Test fun legacyMetadataHasExactFieldBoundariesAndRestoredIdsAreIndependent() {
        val store = EnvironmentFiles(temp.newFolder())
        for (version in 1..3) {
            val bytes = archive(version) {
                writeByte(2)
                writeUTF("home")
                writeInt(7)
                writeByte(1)
                writeUTF("home/ملاحظة")
                writeInt(3)
                writeLong(3)
                writeBytes("abc")
                writeByte(4)
            }
            val env = EnvironmentBackup(store).restore(bytes.inputStream())
            assertEquals(if (version == 1) "debian" else "alpine", env.distribution)
            assertEquals(if (version == 1) "13.7" else "3.22.8", env.release)
            assertEquals("EDITOR=vi", env.variables)
            assertFalse(env.compatibility)
            assertEquals(version == 3, env.inheritShell)
            assertEquals(version == 3, env.inheritDirectory)
            assertEquals(if (version == 3) "curl\npython3" else "", env.packagePlan)
            assertEquals("abc", GuestFiles(store.root(env.id)).read("/home/ملاحظة"))
            assertEquals(env, store.load().single { it.id == env.id })
        }
        assertEquals(3, store.load().map { it.id }.distinct().size)
    }

    @Test fun malformedDirectoryFramesAndRelocationEscapesAreNeverPublished() {
        val store = EnvironmentFiles(temp.newFolder())
        val invalid = listOf(
            archive(2) { writeByte(4) },
            archive(2) { writeByte(2); writeUTF("open"); writeInt(7) },
            archive(2) { writeByte(1); writeUTF("bad-mode"); writeInt(512); writeLong(0) },
            archive(3) { writeByte(5); writeUTF("link"); writeInt(0); writeUTF("../.l2s.outside") },
            archive(3) { writeByte(3); writeUTF("link"); writeInt(0); writeUTF("/other/.l2s.alias") },
            archive(3) + 1.toByte(),
        )
        for (bytes in invalid) {
            assertThrows(IllegalArgumentException::class.java) { EnvironmentBackup(store).restore(bytes.inputStream()) }
            assertTrue(store.directory.listFiles()!!.isEmpty())
        }
    }

    @Test fun stagedAndCommittedRollbacksAreIdempotentAndAffectOnlyTheirOwnInstances() {
        val store = EnvironmentFiles(temp.newFolder())
        val backup = EnvironmentBackup(store)
        val bytes = archive(3)
        val original = backup.restore(bytes.inputStream())
        val unpublished = backup.stage(bytes.inputStream())
        val staged = backup.stage(bytes.inputStream())
        assertEquals(listOf(original), store.load())
        unpublished.close()
        unpublished.rollback()
        assertThrows(IllegalStateException::class.java) { unpublished.publish() }
        val copy = staged.publish()
        staged.close()
        assertTrue(Files.isDirectory(store.root(copy.id).toPath()))
        assertEquals(setOf(copy, original), store.load().toSet())
        staged.rollback()
        staged.rollback()
        assertEquals(listOf(original), store.load())
        assertEquals(listOf(original.id), store.directory.list()!!.toList())
    }
}
