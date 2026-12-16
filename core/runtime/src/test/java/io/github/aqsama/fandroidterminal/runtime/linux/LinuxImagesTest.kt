// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Properties
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class LinuxImagesTest {
    @get:Rule val work = RuntimeWorkspace()
    private val files get() = work.files
    private val alpine = LinuxImages.get("alpine")

    @Test fun catalogSettingsAndLegacyDebianRecordsSurviveReopening() {
        val records = LinuxImages.all.map { image ->
            work.record(image.name, "Ready").copy(
                distribution = image.distribution, release = image.version, shell = image.shell,
            ).also(files::save)
        }
        work.assertOnly(*records.toTypedArray())
        val debian = records.single { it.distribution == "debian" }
        val record = files.instance(debian.id).resolve("record.properties")
        val properties = Properties()
        record.inputStream().use { properties.load(it) }
        properties.remove("distribution")
        properties.remove("release")
        record.outputStream().use { properties.store(it, null) }
        work.assertOnly(*records.toTypedArray())
    }

    @Test fun alpineArchivesPreserveImageShellAndDataUnderANewIdentity() {
        val source = work.ready(work.record("Small tools").copy(
            shell = "/bin/sh", distribution = "alpine", release = "3.22.8",
        ))
        val original = files.root(source.id)
        original.resolve("project.txt").writeText("preserve me")
        val backup = EnvironmentBackup(files)
        val bytes = ByteArrayOutputStream().also { backup.export(source, it) }
        val restored = backup.restore(bytes.toByteArray().inputStream())
        assertNotEquals(source.id, restored.id)
        assertEquals(source.copy(id = restored.id, name = restored.name), restored)
        for (name in listOf("project.txt", ".fandroid-ready")) {
            assertArrayEquals(original.resolve(name).readBytes(), files.root(restored.id).resolve(name).readBytes())
        }
        work.assertOnly(source, restored)
    }

    /** Optional local fixture set, never a request to download during the test. */
    @Test fun officialUbuntuAndAlpineImagesContainTheExpectedArm64Executable() {
        val fixtures = System.getenv("FANDROID_ROOTFS_FIXTURES")
        assumeTrue("Official archive fixtures not supplied", fixtures != null)
        for (distribution in listOf("ubuntu", "alpine")) {
            val image = LinuxImages.get(distribution)
            val archive = File(fixtures, "$distribution-base.tar.gz")
            assertEquals(image.bytes, archive.length())
            val digest = MessageDigest.getInstance("SHA-256")
            DigestInputStream(archive.inputStream(), digest).use { it.transferTo(java.io.OutputStream.nullOutputStream()) }
            assertArrayEquals(image.expectedDigest(), digest.digest())
            val root = work.base.resolve(distribution).apply { mkdir() }
            SafeTarExtractor().extract(archive, root, image.format)
            val guest = GuestFiles(root)
            val shell = guest.resolve(image.shell)
            assertTrue(Files.isExecutable(shell))
            val header = Files.newInputStream(shell).use { it.readNBytes(20) }
            assertEquals(20, header.size)
            assertArrayEquals(byteArrayOf(127, 69, 76, 70, 2, 1), header.copyOf(6)) // ELF64, little endian
            assertArrayEquals(byteArrayOf(183.toByte(), 0), header.copyOfRange(18, 20))
            assertTrue(guest.read("/etc/os-release").contains(distribution, ignoreCase = true))
        }
    }

    @Test fun retiredVersionsAreReadableButDoNotFallBackToTheCurrentInstaller() {
        val old = work.record("Existing", "Ready").copy(release = "13.6")
        files.save(old)
        val payload = files.root(old.id).apply { mkdir() }.resolve("project").apply { writeText("saved") }
        val installer = LinuxInstaller(files, {}, {}, { fail("Unexpected download") })
        assertThrows(IllegalArgumentException::class.java) { installer.install(old, {}, {}) }
        work.assertOnly(old)
        assertEquals("saved", payload.readText())
    }

    @Test fun catalogRejectsAmbiguousOrInconsistentPins() {
        val invalid = with(alpine) { listOf(
            copy(url = url.replace("https:", "http:")), copy(url = url.replace("https://", "https://name@")),
            copy(url = "$url#fragment"), copy(url = "$url?redirect"), copy(format = ArchiveFormat.TAR_XZ),
            copy(sha256 = "０".repeat(64)), copy(sha256 = sha256.dropLast(1)), copy(sha256 = "g".repeat(64)),
            copy(bytes = 0), copy(minimumFreeMiB = 1), copy(imageId = " "), copy(version = ""),
        ) }
        for (image in invalid) assertThrows(image.toString(), IllegalArgumentException::class.java) { image.verifyPin() }
    }

    @Test fun digestDecodingIsCaseIndependentAndNeverSharesMutableArrays() {
        val bytes = ByteArray(32) { (it * 7).toByte() }
        val image = alpine.copy(sha256 = bytes.joinToString("") { "%02X".format(it) })
        image.expectedDigest().fill(0)
        assertArrayEquals(bytes, image.expectedDigest())
        assertArrayEquals(bytes, image.copy(sha256 = image.sha256.lowercase()).expectedDigest())
        image.copy(bytes = 1_048_576, minimumFreeMiB = 1).verifyPin()
        assertThrows(IllegalArgumentException::class.java) { image.copy(bytes = 1_048_577, minimumFreeMiB = 1).verifyPin() }
    }
}
