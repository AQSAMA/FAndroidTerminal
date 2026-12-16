// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StorageIntegrityTest {
    @get:Rule val temp = TemporaryFolder()
    private fun id() = UUID.randomUUID().toString()

    @Test fun installChecksExactLengthAndDigestBeforeExtraction() {
        val installer = LinuxInstaller(EnvironmentFiles(temp.newFolder()), {}, {})
        val image = LinuxImages.all.first().copy(bytes = 3,
            sha256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        val output = ByteArrayOutputStream()
        installer.copyVerified("abc".byteInputStream(), output, image)
        assertEquals("abc", output.toString("UTF-8"))
        for (invalid in listOf("", "ab", "abd", "abcd")) {
            assertThrows(IllegalStateException::class.java) {
                installer.copyVerified(invalid.byteInputStream(), ByteArrayOutputStream(), image)
            }
        }
    }

    @Test fun interruptedInstallRequiresRealMarkerAndSurvivesRepeatedLoads() {
        val files = EnvironmentFiles(temp.newFolder())
        val env = LinuxEnvironment(id(), "Test", "Installing")
        files.save(env)
        val marker = files.root(env.id).apply { mkdirs() }.resolve(".fandroid-ready")
        Files.createSymbolicLink(marker.toPath(), temp.newFile().toPath())
        assertFalse(files.load().single().ready)
        Files.delete(marker.toPath())
        marker.writeText("ready")
        assertTrue(files.load().single().ready)
        assertTrue(EnvironmentFiles(files.directory).load().single().ready)
    }

    @Test fun interruptedRestoreNeverTreatsAnUncertainRecordOrLinkedInstanceAsDisposable() {
        val files = EnvironmentFiles(temp.newFolder())
        val dir = files.instance(id()).apply { mkdirs() }
        dir.resolve("restore.pending").writeText("pending")
        dir.resolve("record.properties").mkdir()
        val outside = temp.newFolder()
        val marker = outside.resolve("restore.pending").apply { writeText("outside") }
        outside.resolve("record.properties").writeText("name=outside")
        Files.createSymbolicLink(files.instance(id()).toPath(), outside.toPath())
        files.recoverRestores()
        assertEquals("outside", marker.readText())
        assertTrue(files.load().isEmpty())
        assertTrue(dir.resolve("restore.pending").isFile)
    }

    @Test fun duplicateAndOutOfOrderBackupEntriesLeaveNoRegisteredEnvironment() {
        val files = EnvironmentFiles(temp.newFolder())
        for (path in listOf(".fandroid-ready", "other/entry", "root//entry", "./entry")) {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { out ->
                out.writeUTF("FANDROID-BACKUP-1")
                out.writeUTF("Test")
                out.writeUTF("1.1.1.1")
                out.writeBoolean(false)
                out.writeUTF("/root")
                out.writeUTF("/bin/sh")
                out.writeUTF("")
                for (entry in listOf(".fandroid-ready", path)) {
                    out.writeByte(1)
                    out.writeUTF(entry)
                    out.writeInt(0)
                    out.writeLong(0)
                }
                out.writeByte(0)
            }
            assertThrows(Exception::class.java) { EnvironmentBackup(files).restore(bytes.toByteArray().inputStream()) }
            assertTrue(files.directory.listFiles()!!.isEmpty())
        }
    }

    @Test fun tarRequiresValidCompressionFooterAfterEndBlocks() {
        for (format in ArchiveFormat.entries) {
            val original = TarFixture.build(listOf(TarFixture.Entry.File("payload", ByteArray(513))), format)
            val archive = temp.newFile().apply { writeBytes(original.copyOf(original.size - 3)) }
            assertThrows(IOException::class.java) {
                SafeTarExtractor().extract(archive, temp.newFolder(), format)
            }
        }
    }

    @Test fun noLaunchWhenCancelledDuringConfiguration() {
        val files = EnvironmentFiles(temp.newFolder())
        val env = LinuxEnvironment(id(), "Test")
        files.save(env)
        var cancelled = false
        val installer = LinuxInstaller(files, { if (cancelled) throw CancellationException() }, {},
            { file -> file.writeBytes(TarFixture.buildXz(listOf(TarFixture.Entry.Dir("usr")))) })
        assertThrows(CancellationException::class.java) {
            installer.install(env, { cancelled = true }, { fail("Probe should not run after cancellation") })
        }
        assertFalse(files.root(env.id).exists())
        assertFalse(files.instance(env.id).resolve("download.part").exists())
        assertFalse(files.instance(env.id).resolve("staging").exists())
    }

    @Test fun guestFileCancellationAndReplacementRespectExistingDirectories() {
        val root = temp.newFolder()
        val folder = root.resolve("projects").apply { mkdir() }
        assertThrows(IllegalArgumentException::class.java) {
            GuestFiles(root).write("/projects", "text".byteInputStream(), true)
        }
        assertTrue(folder.isDirectory)
        assertThrows(CancellationException::class.java) { GuestFiles(root) { throw CancellationException() }.usage() }
        val env = LinuxEnvironment(id(), "Test")
        assertEquals(env.shell, EnvironmentStartup.resolve(env, GuestFiles(root), "/projects", null).shell)
        assertThrows(CancellationException::class.java) {
            EnvironmentStartup.resolve(env, GuestFiles(root) { throw CancellationException() }, "/projects", null)
        }
    }

    @Test fun launcherSnapshotsApprovedArgumentsAndDocumentParentsUseSegmentBoundaries() {
        val source = mutableListOf("/bin/tool", "hello world")
        val launcher = CliLauncher(id(), "Tool", id(), "/root", source).validated()
        source.clear()
        assertEquals(listOf("/bin/tool", "hello world"), launcher.arguments)
        val doc = GuestDocumentId.parse("one://root//nested/file:1")
        assertEquals(listOf("one:/root/nested", "one:/root/nested/file:1"), doc.ancestry(GuestDocumentId.parse("one:/root/nested")))
        assertThrows(IllegalArgumentException::class.java) { doc.ancestry(GuestDocumentId.parse("one:/root/nest")) }
    }

    @Test fun qualifiedDescriptionsDoNotLeakBetweenArchitecturesAndDuplicatesKeepFirstCandidate() {
        val rows = PackageMetadata.apt(
            "foo/main 3 arm64\nfoo/main 2 arm64\nfoo/main 4 all",
            "foo/local 1 arm64",
            "foo - general\nfoo:arm64 - native\nfoo:amd64 - other"
        )
        assertEquals(2, rows.size)
        assertEquals("native", rows.first().description)
        assertEquals("general", rows.last().description)
        assertEquals("3", rows.first().candidate)
        assertEquals("1", rows.first().installed)
    }

    @Test fun longDetailsAreBoundedAndCrLfApkDatabaseIgnoresFileEntries() {
        val pkg = GuestPackage("foo", "1", "2", "arm64", "stable")
        val control = "Package: foo\nArchitecture: arm64\nVersion: 2\nDescription: first\n" +
            " details\n".repeat(3000) + "Size: 222\n"
        val details = PackageMetadata.aptDetails(pkg, control)
        assertEquals(12000, details.description.length)
        assertEquals(222L, details.downloadBytes)
        val apk = PackageMetadata.apk("", "foo-2-r0\nbar-1-r0", "aarch64",
            metadata = "P:foo\r\nI:128\r\nT:first\r\nF:bin\r\nR:foo\r\n\r\nP:bar\r\nI:256\r\nT:second")
        assertEquals(listOf(128L, 256L), apk.map { it.installedBytes })
        assertEquals(listOf("first", "second"), apk.map { it.description })
    }
}
