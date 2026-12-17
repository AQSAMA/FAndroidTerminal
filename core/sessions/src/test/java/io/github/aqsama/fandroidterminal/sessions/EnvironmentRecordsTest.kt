// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import io.github.aqsama.fandroidterminal.runtime.linux.EnvironmentFiles
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EnvironmentRecordsTest {
    @get:Rule val temp = TemporaryFolder()
    private val guest = LinuxEnvironment(UUID.randomUUID().toString(), "Debian", "Ready", packagePlan = "git")

    private fun fixture(): EnvironmentRecords {
        val records = EnvironmentRecords(EnvironmentFiles(temp.newFolder()))
        records.save(guest)
        records.files.root(guest.id).apply { mkdirs() }.resolve(".fandroid-ready").writeText("verified")
        return records
    }

    @Test fun cancellationAfterTombstoneKeepsRetryableStateAndRetryRemovesInstanceOnce() {
        val records = fixture()
        val files = records.files
        var checks = 0
        assertThrows(CancellationException::class.java) {
            records.delete(guest) { if (++checks == 2) throw CancellationException() }
        }
        assertTrue(files.root(guest.id).exists())
        val interrupted = files.load().single()
        assertTrue(interrupted.state.startsWith("Deletion incomplete"))
        assertEquals(interrupted, records.get(guest.id))
        records.delete(interrupted) {}
        assertTrue(records.environments.value.isEmpty())
        assertTrue(files.load().isEmpty())
        assertFalse(files.instance(guest.id).exists())
    }

    @Test fun initialCancellationKeepsOriginalRecordWithoutCreatingATombstone() {
        val records = fixture()
        assertThrows(CancellationException::class.java) { records.delete(guest) { throw CancellationException() } }
        assertEquals(guest, records.get(guest.id))
        assertEquals(guest, records.files.load().single())
    }

    @Test fun retryFailuresReachTheCallerWithoutMakingTheGuestUnlaunchable() {
        for (failure in listOf(CancellationException(), IOException("disk full"))) {
            val records = fixture()
            val actual = assertThrows(Exception::class.java) {
                records.provision(guest, { it.copy(startDirectory = "/srv") }) { throw failure }
            }
            assertSame(failure, actual)
            val saved = records.files.load().single()
            assertTrue(saved.ready)
            assertEquals(if (failure is CancellationException) PACKAGE_CANCELLED else PACKAGE_FAILED, saved.provisioning)
            assertEquals("/srv", saved.startDirectory)
            assertEquals(saved, records.get(guest.id))
            records.provision(saved, { it }) {}
            assertEquals("Complete", records.files.load().single().provisioning)
        }
    }

    @Test fun finalizationFailureDoesNotLeaveTheScreenStuckInProgress() {
        val records = fixture()
        val failure = assertThrows(IOException::class.java) {
            records.provision(guest, { throw IOException("cannot resolve defaults") }) {}
        }
        assertEquals("cannot resolve defaults", failure.message)
        assertEquals("Complete", records.get(guest.id).provisioning)
        assertTrue(records.get(guest.id).ready)
        records.reload()
        assertEquals(PACKAGE_FAILED, records.get(guest.id).provisioning)
    }

    @Test fun startupNormalizesInterruptedPackagesWithoutReplayingOrChangingCompletedOnes() {
        val records = fixture()
        val files = records.files
        val cache = temp.newFolder()
        files.save(guest.copy(state = "Installing"))
        records.open(cache)
        assertEquals("Pending", records.get(guest.id).provisioning)
        for ((before, expected) in mapOf("Installing packages" to PACKAGE_FAILED, "Complete" to "Complete", "Skipped" to "Skipped")) {
            files.save(guest.copy(provisioning = before))
            records.open(cache)
            assertEquals(expected, records.get(guest.id).provisioning)
            assertEquals(before, files.load().single().provisioning)
        }
    }
}
