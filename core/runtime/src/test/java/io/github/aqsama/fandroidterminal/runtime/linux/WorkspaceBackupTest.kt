// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.RandomAccessFile
import java.util.Base64
import java.util.concurrent.CancellationException
import javax.crypto.AEADBadTagException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class WorkspaceBackupTest {
    @get:Rule val work = RuntimeWorkspace()
    private val files get() = work.files
    private val cache get() = work.cache
    private val backup by lazy { WorkspaceBackup(files, cache) }
    private val password get() = "password1".toCharArray()
    private val profile = "export EDITOR=vi"
    private val settings = "settings".toByteArray()

    private fun installed(name: String = "Alpine"): LinuxEnvironment {
        val env = work.ready(work.record(name).copy(shell = "/bin/sh", distribution = "alpine", release = "3.22.8"))
        files.root(env.id).resolve("root/.profile").writeText(profile)
        return env
    }

    private fun bundle(vararg guests: LinuxEnvironment, encrypted: Boolean = false, portable: ByteArray = settings): ByteArray {
        val output = ByteArrayOutputStream()
        backup.export(portable, guests.toList(), output, if (encrypted) password else null)
        assertTrue(cache.list()!!.isEmpty())
        return output.toByteArray()
    }

    private fun intact(vararg guests: LinuxEnvironment) {
        work.assertOnly(*guests)
        for (env in guests) assertEquals(profile, files.root(env.id).resolve("root/.profile").readText())
        assertTrue(cache.list()!!.isEmpty())
    }

    private fun ByteArray.changed() = copyOf().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }

    @Test fun encryptedMultiRecordRoundTripRestoresAnIndependentGuest() {
        val env = installed()
        val payload = ByteArray(150_000) { (it % 251).toByte() }
        files.root(env.id).resolve("large").writeBytes(payload)
        val bytes = bundle(env, encrypted = true)
        assertFalse(bytes.toString(Charsets.ISO_8859_1).contains("export EDITOR"))
        assertThrows(BackupPasswordRequired::class.java) { backup.prepare(bytes.inputStream()) }
        intact(env)
        val result = backup.restore(bytes.inputStream(), password)
        assertArrayEquals(settings, result.settings)
        val id = result.identities.getValue(env.id)
        assertNotEquals(env.id, id)
        val restored = files.load().single { it.id == id }
        assertEquals(env.copy(id = id, name = restored.name), restored)
        for (guest in listOf(env, restored)) assertArrayEquals(payload, files.root(guest.id).resolve("large").readBytes())
        intact(env, restored)
    }

    @Test fun wrongCredentialsDamagedTagsAndInvalidEofCannotReachSettingsValidation() {
        val env = installed()
        val bytes = bundle(env, encrypted = true)
        fun reject(data: ByteArray, expected: Class<out Exception>, key: CharArray = password) {
            assertThrows(expected) {
                backup.restore(data.inputStream(), key, validateSettings = { fail("Unauthenticated settings") })
            }
            intact(env)
        }
        reject(bytes, AEADBadTagException::class.java, "password2".toCharArray())
        reject(bytes.changed(), AEADBadTagException::class.java)
        reject(bytes.copyOf(bytes.size - 1), EOFException::class.java)
        reject(bytes + 1.toByte(), IllegalArgumentException::class.java)
    }

    @Test fun plaintextIntegrityAndSettingsValidationBothPrecedePublication() {
        val env = installed()
        val bytes = bundle(env)
        assertThrows(IllegalArgumentException::class.java) {
            backup.restore(bytes.changed().inputStream(), validateSettings = { fail("Broken archive") })
        }
        assertThrows(IllegalArgumentException::class.java) { backup.restore(bytes.inputStream(), password) }
        val invalid = IllegalArgumentException("Invalid settings")
        assertSame(invalid, assertThrows(IllegalArgumentException::class.java) {
            backup.restore(bytes.inputStream(), validateSettings = { throw invalid })
        })
        intact(env)
        val settingsOnly = backup.restore(bytes.inputStream(), restoreEnvironments = false)
        assertArrayEquals(settings, settingsOnly.settings)
        assertTrue(settingsOnly.identities.isEmpty())
        intact(env)
    }

    @Test fun authenticatedPreviewCanRestoreOnlyTheSelectedGuest() {
        val first = installed("Office")
        val second = installed("Travel")
        val bytes = bundle(first, second, encrypted = true)
        backup.prepare(bytes.inputStream(), password).use { plan ->
            val expected = listOf(first, second).map { WorkspaceBackup.Entry(it.id, it.name, it.distribution, it.release) }
            assertEquals(expected, plan.environments)
            val result = plan.restore(setOf(second.id))
            assertEquals(setOf(second.id), result.identities.keys)
            val restored = second.copy(id = result.identities.getValue(second.id), name = "Travel restored")
            intact(first, second, restored)
        }
    }

    @Test fun reviewOwnsItsSettingsAndOnlySuccessfullyAdmittedRequestsConsumeIt() {
        val env = installed()
        val ids = setOf(env.id)
        val bytes = bundle(env)
        backup.prepare(bytes.inputStream(), validateSettings = { it.fill(42) }).use { plan ->
            plan.settings.fill(99)
            assertArrayEquals("settings".toByteArray(), plan.settings)
            assertEquals(1, cache.list()!!.size)
            assertThrows(IllegalArgumentException::class.java) { plan.restore(setOf(work.record().id)) }
            assertThrows(CancellationException::class.java) { plan.restore(ids, checkCancelled = { throw CancellationException() }) }
            assertTrue(plan.isAvailable)
            assertArrayEquals(settings, plan.restore(ids).settings)
            assertFalse(plan.isAvailable)
            assertThrows(IllegalStateException::class.java) { plan.restore(ids) }
            assertEquals(2, files.load().size)
            assertTrue(cache.list()!!.isEmpty())
        }
    }

    @Test fun closingOneReviewCannotInvalidateAnotherOrLeaveStaleFiles() {
        val env = installed()
        val bytes = bundle(env)
        backup.prepare(bytes.inputStream()).use { stale ->
            backup.prepare(bytes.inputStream()).use { active ->
                assertNotEquals(stale.reviewId, active.reviewId)
                stale.close()
                assertThrows(IllegalStateException::class.java) { stale.restore(setOf(env.id)) }
                assertTrue(active.isAvailable)
                assertEquals(1, cache.list()!!.size)
            }
        }
        intact(env)
    }

    @Test fun invalidSecondArchiveRollsBackAnAlreadyDecodedFirstGuest() {
        val first = installed("First")
        val second = installed("Second")
        files.root(second.id).resolve("large").writeBytes(ByteArray(20_000))
        val bytes = bundle(first, second)
        backup.prepare(bytes.inputStream()).use { plan ->
            val secondArchive = cache.listFiles()!!.single { it.length() > 20_000 }
            var truncated = false
            assertThrows(IllegalArgumentException::class.java) {
                plan.restore(setOf(first.id, second.id), report = {
                    assertEquals(setOf(first, second), files.load().toSet())
                    if (!truncated) {
                        RandomAccessFile(secondArchive, "rw").use { it.setLength(1) }
                        truncated = true
                    }
                })
            }
            assertTrue(truncated)
            assertFalse(plan.isAvailable)
            intact(first, second)
        }
    }

    @Test fun equalLengthStagedChangesInvalidateTheReviewDigest() {
        val env = installed()
        val bytes = bundle(env)
        backup.prepare(bytes.inputStream()).use { plan ->
            val archive = cache.listFiles()!!.single()
            val offset = archive.readBytes().toString(Charsets.ISO_8859_1).indexOf(profile)
            assertTrue(offset >= 0)
            RandomAccessFile(archive, "rw").use { it.seek(offset.toLong()); it.writeByte('E'.code) }
            val failure = assertThrows(IllegalArgumentException::class.java) { plan.restore(setOf(env.id)) }
            assertTrue("Staged backup changed" in failure.message.orEmpty())
            assertFalse(plan.isAvailable)
            intact(env)
        }
    }

    @Test fun cancellationBeforeReviewOrDuringStagingCannotPublish() {
        val env = installed()
        val bytes = bundle(env)
        val cancelled = WorkspaceBackup(files, cache, { throw CancellationException() })
        assertThrows(CancellationException::class.java) { cancelled.restore(bytes.inputStream()) }
        intact(env)
        backup.prepare(bytes.inputStream()).use { plan ->
            var started = false
            val ids = setOf(env.id)
            assertThrows(CancellationException::class.java) {
                plan.restore(ids, checkCancelled = { if (started) throw CancellationException() }, report = { started = true })
            }
            assertTrue(started)
            assertFalse(plan.isAvailable)
            assertThrows(IllegalStateException::class.java) { plan.restore(ids) }
            intact(env)
        }
    }

    @Test fun exportRejectsDuplicatesAndEnforcesPortableSettingsSizeBeforeStaging() {
        val env = installed()
        assertThrows(IllegalArgumentException::class.java) { bundle(env, env) }
        val max = ByteArray(1024 * 1024) { it.toByte() }
        assertThrows(IllegalArgumentException::class.java) { bundle(portable = max + 0.toByte()) }
        val bytes = bundle(portable = max)
        assertArrayEquals(max, backup.restore(bytes.inputStream()).settings)
        intact(env)
    }

    @Test fun encryptedSettingsFromThePreviousReleaseRemainReadable() {
        // Synthetic settings-only archive written by the untouched v1 writer at 0f32228.
        val bytes = Base64.getDecoder().decode(
            "ABRGQU5EUk9JRC1XT1JLU1BBQ0UtMQH2RyXy27xQFCD2nveuChND9WBIB1bycMhcMod3AAAAN+UYoAPV2XDcXRI3OO4vMJPxND4B32KJUEGlTvRtoeaXkfVWle4rihWFNM9P0xcFNgZ/Pji8zAADTSCFt9Q/rq1xORICjYRTAAAAAC2VTLLmqTp7BMbyI+wYdhA="
        )
        val restored = backup.restore(bytes.inputStream(), "fixture password".toCharArray())
        assertEquals("legacy settings", restored.settings.toString(Charsets.UTF_8))
        assertTrue(restored.identities.isEmpty())
        intact()
    }
}
