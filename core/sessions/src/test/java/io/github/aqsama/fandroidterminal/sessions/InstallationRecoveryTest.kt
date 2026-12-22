// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import io.github.aqsama.fandroidterminal.runtime.linux.EnvironmentFiles
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InstallationRecoveryTest {
    @get:Rule val temp = TemporaryFolder()

    private fun fixture(provisioning: String = ""): Pair<EnvironmentFiles, LinuxEnvironment> {
        val files = EnvironmentFiles(temp.newFolder())
        val latest = LinuxEnvironment(UUID.randomUUID().toString(), "Debian", "Installing",
            packagePlan = "git", provisioning = provisioning, startDirectory = "/srv", shell = "/bin/sh")
        files.save(latest)
        return files to latest
    }

    private suspend fun cancelled(
        files: EnvironmentFiles,
        environment: LinuxEnvironment,
    ): LinuxEnvironment = coroutineScope {
        var published: LinuxEnvironment? = null
        launch {
            currentCoroutineContext().cancel()
            recoverInstallation(environment, CancellationException(), files, {
                withContext(Dispatchers.IO) { files.save(it) }
                published = it
            }, { _, error -> throw AssertionError(error) })
        }.join()
        checkNotNull(published)
    }

    @Test fun cancellationBeforePromotionPublishesRetryableStatus() = runBlocking {
        val (files, environment) = fixture()
        val result = cancelled(files, environment)
        assertTrue(result.state.startsWith("Cancelled"))
        assertEquals(result, files.load().single())
    }

    @Test fun cancellationAfterPromotionKeepsGuestConfigurationAndRetryablePackages() = runBlocking {
        val (files, environment) = fixture("Installing packages")
        val root = files.root(environment.id).apply { mkdirs() }
        root.resolve(".fandroid-ready").writeText("verified")
        val result = cancelled(files, environment)
        assertTrue(result.ready)
        assertTrue(result.provisioning.startsWith("Cancelled; rootfs ready"))
        assertEquals(environment.startDirectory, result.startDirectory)
        assertEquals(environment.shell, result.shell)
        assertEquals(environment.packagePlan, result.packagePlan)
        assertEquals(result, files.load().single())
    }

    @Test fun completedProvisioningIsNotReplacedByStaleStartupState() = runBlocking {
        val (files, environment) = fixture("Complete")
        files.root(environment.id).apply { mkdirs() }.resolve(".fandroid-ready").writeText("verified")
        val result = cancelled(files, environment)
        assertTrue(result.ready)
        assertEquals("Complete", files.load().single().provisioning)
    }

    @Test fun linksToRootOrReadyMarkerCannotPromoteAnInterruptedInstall() = runBlocking {
        val (linkedFiles, linked) = fixture()
        val outside = temp.newFolder()
        val marker = outside.resolve(".fandroid-ready").apply { writeText("not an installed root") }.toPath()
        Files.createSymbolicLink(linkedFiles.root(linked.id).toPath(), outside.toPath())
        assertFalse(cancelled(linkedFiles, linked).ready)

        val (files, environment) = fixture()
        val root = files.root(environment.id).apply { mkdirs() }.toPath()
        Files.createSymbolicLink(root.resolve(".fandroid-ready"), marker)
        assertFalse(cancelled(files, environment).ready)
        assertFalse(files.load().single().ready)
    }

    @Test fun diskFailureReportsBothErrorsWhileAnotherOperationStaysActive() = runBlocking {
        val (files, environment) = fixture()
        val sibling = launch { awaitCancellation() }
        var attempts = 0
        val fallback = CompletableDeferred<Pair<LinuxEnvironment, Exception>>()
        recoverInstallation(environment, IOException("disk full"), files,
            { attempts++; throw IOException("cannot update status") },
            { result, error -> fallback.complete(result to error) })
        val (result, error) = withTimeout(2000) { fallback.await() }
        assertTrue(result.state.contains("disk full"))
        assertEquals("cannot update status", error.message)
        assertEquals(1, attempts)
        // The durable record was not rewritten. A fresh reader describes it as interrupted.
        val saved = files.instance(environment.id).resolve("record.properties")
        assertTrue(saved.readText().contains("state=Installing"))
        assertTrue(files.load().single().state.startsWith("Interrupted"))
        assertTrue(sibling.isActive)
        sibling.cancelAndJoin()
    }
}
