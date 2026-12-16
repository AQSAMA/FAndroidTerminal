// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.io.*
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CancellationException

class WorkspaceBackupTest {
    @get:Rule val temp = TemporaryFolder()
    private fun environment(files: EnvironmentFiles): LinuxEnvironment {
        val env = LinuxEnvironment(UUID.randomUUID().toString(), "Alpine", state = "Ready", shell = "/bin/sh", distribution = "alpine", release = "3.22.8")
        files.save(env)
        files.root(env.id).mkdirs()
        File(files.root(env.id), ".fandroid-ready").writeText("ready")
        File(files.root(env.id), "root").mkdir()
        File(files.root(env.id), "root/.profile").writeText("export EDITOR=vi")
        return env
    }
    @Test fun encryptedRoundTripPreservesFullFilesAndMapsNewIdentity() {
        val files = EnvironmentFiles(temp.newFolder()); val env = environment(files)
        File(files.root(env.id), "large").writeBytes(ByteArray(150_000) { (it % 251).toByte() })
        val backup = WorkspaceBackup(files, temp.newFolder())
        val bytes = ByteArrayOutputStream()
        backup.export("settings".toByteArray(), listOf(env), bytes, "a password".toCharArray())
        assertFalse(bytes.toString("ISO-8859-1").contains("export EDITOR"))
        assertThrows(BackupPasswordRequired::class.java) { backup.prepare(bytes.toByteArray().inputStream()) }
        val result = backup.restore(bytes.toByteArray().inputStream(), "a password".toCharArray())
        assertEquals("settings", result.settings.toString(Charsets.UTF_8))
        val id = result.identities.getValue(env.id); assertNotEquals(env.id, id)
        assertEquals("export EDITOR=vi", File(files.root(id), "root/.profile").readText())
        assertEquals("alpine", files.load().first { it.id == id }.distribution)
        assertArrayEquals(File(files.root(env.id), "large").readBytes(), File(files.root(id), "large").readBytes())
    }
    @Test fun wrongPasswordAndTamperingNeverPromoteEnvironments() {
        val files = EnvironmentFiles(temp.newFolder()); val env = environment(files); val cache = temp.newFolder()
        val backup = WorkspaceBackup(files, cache)
        val out = ByteArrayOutputStream(); backup.export(byteArrayOf(), listOf(env), out, "password1".toCharArray())
        assertThrows(Exception::class.java) { backup.restore(out.toByteArray().inputStream(), "password2".toCharArray()) }
        val changed = out.toByteArray().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        assertThrows(Exception::class.java) { backup.restore(changed.inputStream(), "password1".toCharArray()) }
        assertEquals(listOf(env), files.load()); assertTrue(cache.listFiles()!!.isEmpty())
    }
    @Test fun unencryptedIntegrityAndSettingsValidationPrecedePromotion() {
        val files = EnvironmentFiles(temp.newFolder()); val env = environment(files); val backup = WorkspaceBackup(files, temp.newFolder())
        val out = ByteArrayOutputStream(); backup.export("settings".toByteArray(), listOf(env), out)
        assertThrows(IllegalArgumentException::class.java) {
            backup.restore(out.toByteArray().inputStream(), validateSettings = { throw IllegalArgumentException("Invalid settings") })
        }
        val changed = out.toByteArray().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        assertThrows(IllegalArgumentException::class.java) { backup.restore(changed.inputStream()) }
        assertEquals(listOf(env), files.load())
        val settingsOnly = backup.restore(out.toByteArray().inputStream(), restoreEnvironments = false)
        assertTrue(settingsOnly.identities.isEmpty()); assertEquals(listOf(env), files.load())
    }
    @Test fun authenticatedPreviewCanRestoreOneSelectedEnvironment() {
        val files = EnvironmentFiles(temp.newFolder()); val first = environment(files); val second = environment(files)
        val backup = WorkspaceBackup(files, temp.newFolder()); val out = ByteArrayOutputStream()
        backup.export("settings".toByteArray(), listOf(first, second), out, "password1".toCharArray())
        backup.prepare(out.toByteArray().inputStream(), "password1".toCharArray()).use { plan ->
            assertEquals(setOf(first.id, second.id), plan.environments.map { it.originalId }.toSet())
            val restored = plan.restore(setOf(second.id))
            assertEquals(setOf(second.id), restored.identities.keys)
            assertEquals(3, files.load().size)
        }
    }
    @Test fun cancellationRemovesStagingAndLeavesOriginalUntouched() {
        val files = EnvironmentFiles(temp.newFolder()); val env = environment(files); val cache = temp.newFolder()
        val out = ByteArrayOutputStream(); WorkspaceBackup(files, cache).export(byteArrayOf(), listOf(env), out)
        val backup = WorkspaceBackup(files, cache, { throw CancellationException() })
        assertThrows(CancellationException::class.java) { backup.restore(out.toByteArray().inputStream()) }
        assertTrue(cache.listFiles()!!.isEmpty()); assertEquals(listOf(env), files.load())
    }

    @Test fun reviewIsOneShotAndSettingsAreNotAliasedToValidatorOrCaller() {
        val files = EnvironmentFiles(temp.newFolder())
        val cache = temp.newFolder()
        val source = environment(files)
        val backup = WorkspaceBackup(files, cache)
        val original = byteArrayOf(1, 2, 3)
        val out = ByteArrayOutputStream().also { backup.export(original, listOf(source), it) }
        backup.prepare(out.toByteArray().inputStream(), validateSettings = { it.fill(42) }).use { plan ->
            assertTrue(plan.isAvailable)
            plan.settings.fill(99)
            assertArrayEquals(original, plan.settings)
            assertEquals(1, cache.listFiles()!!.size)
            assertThrows(IllegalArgumentException::class.java) { plan.restore(setOf(UUID.randomUUID().toString())) }
            assertTrue(plan.isAvailable)
            assertArrayEquals(original, plan.restore(setOf(source.id)).settings)
            assertFalse(plan.isAvailable)
            assertThrows(IllegalStateException::class.java) { plan.restore(setOf(source.id)) }
            assertTrue(cache.listFiles()!!.isEmpty())
            assertEquals(2, files.load().size)
        }
    }

    @Test fun closedReviewCannotPublishAndDoesNotAffectAnotherReview() {
        val files = EnvironmentFiles(temp.newFolder())
        val cache = temp.newFolder()
        val source = environment(files)
        val backup = WorkspaceBackup(files, cache)
        val bytes = ByteArrayOutputStream().also { backup.export(byteArrayOf(), listOf(source), it) }.toByteArray()
        val stale = backup.prepare(bytes.inputStream())
        backup.prepare(bytes.inputStream()).use { current ->
            assertNotEquals(stale.reviewId, current.reviewId)
            stale.close()
            assertThrows(IllegalStateException::class.java) { stale.restore(setOf(source.id)) }
            assertTrue(current.isAvailable)
            assertEquals(1, cache.listFiles()!!.size)
        }
        assertTrue(cache.listFiles()!!.isEmpty())
        assertEquals(listOf(source), files.load())
    }

    @Test fun invalidSecondArchiveAfterReviewNeverPublishesTheFirst() {
        val files = EnvironmentFiles(temp.newFolder())
        val cache = temp.newFolder()
        val first = environment(files)
        val second = environment(files)
        File(files.root(second.id), "large").writeBytes(ByteArray(20_000))
        val backup = WorkspaceBackup(files, cache)
        val bytes = ByteArrayOutputStream().also { backup.export(byteArrayOf(), listOf(first, second), it) }.toByteArray()
        backup.prepare(bytes.inputStream()).use { plan ->
            assertThrows(IllegalArgumentException::class.java) {
                plan.restore(setOf(first.id, second.id), report = {
                    // While decoding the first environment the public catalog is unchanged.
                    assertEquals(setOf(first, second), files.load().toSet())
                    cache.listFiles().orEmpty().filter { file -> file.length() > 20_000 }.forEach { file ->
                        java.io.RandomAccessFile(file, "rw").use { partial -> partial.setLength(1) }
                    }
                })
            }
            assertFalse(plan.isAvailable)
            assertTrue(cache.listFiles()!!.isEmpty())
            assertEquals(setOf(first.id, second.id), files.directory.list()!!.toSet())
        }
    }

    @Test fun wrongFooterNeverInvokesSettingsValidation() {
        val files = EnvironmentFiles(temp.newFolder())
        val cache = temp.newFolder()
        val backup = WorkspaceBackup(files, cache)
        val password = "password1".toCharArray()
        val bytes = ByteArrayOutputStream().also { backup.export(byteArrayOf(1), emptyList(), it, password) }.toByteArray()
        for (broken in listOf(bytes.dropLast(1).toByteArray(), bytes + 1.toByte())) {
            assertThrows(Exception::class.java) {
                backup.prepare(broken.inputStream(), password) { fail("Validation cannot run before authenticating EOF") }
            }
        }
        assertTrue(cache.listFiles()!!.isEmpty())
    }

    @Test fun cancellationDuringStagingConsumesPlanAndRemovesNewTrees() {
        val files = EnvironmentFiles(temp.newFolder())
        val cache = temp.newFolder()
        val source = environment(files)
        val backup = WorkspaceBackup(files, cache)
        val bytes = ByteArrayOutputStream().also { backup.export(byteArrayOf(), listOf(source), it) }.toByteArray()
        backup.prepare(bytes.inputStream()).use { plan ->
            var started = false
            assertThrows(CancellationException::class.java) {
                plan.restore(setOf(source.id), checkCancelled = { if (started) throw CancellationException() },
                    report = { started = true })
            }
            assertFalse(plan.isAvailable)
            assertThrows(IllegalStateException::class.java) { plan.restore(setOf(source.id)) }
        }
        assertEquals(listOf(source.id), files.directory.list()!!.toList())
        assertTrue(cache.listFiles()!!.isEmpty())
    }

    @Test fun opensThePreviousReleaseEncryptedFormat() {
        // The untouched v1 writer at 0f32228 wrote this synthetic settings-only backup.
        val bytes = java.util.Base64.getDecoder().decode(
            "ABRGQU5EUk9JRC1XT1JLU1BBQ0UtMQH2RyXy27xQFCD2nveuChND9WBIB1bycMhcMod3AAAAN+UYoAPV2XDcXRI3OO4vMJPxND4B32KJUEGlTvRtoeaXkfVWle4rihWFNM9P0xcFNgZ/Pji8zAADTSCFt9Q/rq1xORICjYRTAAAAAC2VTLLmqTp7BMbyI+wYdhA="
        )
        val backup = WorkspaceBackup(EnvironmentFiles(temp.newFolder()), temp.newFolder())
        val restored = backup.restore(bytes.inputStream(), "fixture password".toCharArray())
        assertEquals("legacy settings", restored.settings.toString(Charsets.UTF_8))
        assertTrue(restored.identities.isEmpty())
    }

    @Test fun changingOnlyTheStagedFileBytesStillInvalidatesTheReview() {
        val files = EnvironmentFiles(temp.newFolder())
        val cache = temp.newFolder()
        val source = environment(files)
        val backup = WorkspaceBackup(files, cache)
        val bytes = ByteArrayOutputStream().also { backup.export(byteArrayOf(), listOf(source), it) }.toByteArray()
        backup.prepare(bytes.inputStream()).use { plan ->
            val stage = cache.listFiles()!!.single()
            val raw = stage.readBytes()
            val payload = "export EDITOR=vi".toByteArray()
            val index = (0..raw.size - payload.size).first { pos -> payload.indices.all { raw[pos + it] == payload[it] } }
            raw[index] = 'E'.code.toByte()
            stage.writeBytes(raw)
            val failure = assertThrows(IllegalArgumentException::class.java) { plan.restore(setOf(source.id)) }
            assertTrue(failure.message.orEmpty().contains("Staged backup changed"))
            assertFalse(plan.isAvailable)
        }
        assertEquals(listOf(source), files.load())
        assertTrue(cache.listFiles()!!.isEmpty())
    }
}
