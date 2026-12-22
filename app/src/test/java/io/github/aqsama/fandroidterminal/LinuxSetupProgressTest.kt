// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import org.junit.Assert.*
import org.junit.Test

class LinuxSetupProgressTest {
    @Test fun downloadCompletionIsNotGuestReadiness() {
        val stages = listOf(
            "Preparing installation…", "Downloading Ubuntu (29 MiB)…", "Downloading Ubuntu: 0%",
            "Downloading Ubuntu: 100%", "Extracting Ubuntu…",
            "Configuring DNS, certificates and storage…", "Checking the guest runtime…",
        ).map { requireNotNull(LinuxSetupProgress.parse(it)) }
        assertEquals(SystemStep.entries, stages.map { it.step }.distinct())
        assertEquals(listOf(null, null, 0, 100, null, null, null), stages.map { it.downloadPercent })
        assertNull(LinuxSetupProgress.parse("Ready"))
        assertNull(LinuxSetupProgress.parse("Provisioning packages…"))
    }

    @Test fun filenamesAndBadReportsNeverBecomeDownloadProgress() {
        for (stage in listOf(
            "Backing up Downloading Alpine: 81%", "Restoring Downloading Alpine: 0%",
            "Downloading Debian: 101%", "Downloading Debian: -1%", "Downloading Debian: 12% failed",
            "Downloading : 50%", "Image verification failed. Nothing was installed. Retry the download.",
        )) assertNull(stage, LinuxSetupProgress.parse(stage))
    }

    @Test fun handoffUsesIdentityEvenWithDuplicateNamesAndAnInterruptedInstall() {
        val previous = LinuxEnvironment("a", "مشروع", state = "Ready")
        val other = previous.copy(id = "b", name = "B")
        val target = previous.copy(id = "c", state = "Interrupted — retry installation")
        val guests = listOf(previous, other, target)
        assertEquals(listOf(target, previous, other), guests.withSetupFirst("c"))
        assertEquals(previous, guests.first())
        assertSame(guests, guests.withSetupFirst("removed"))
        assertSame(guests, guests.withSetupFirst(null))
    }
}
