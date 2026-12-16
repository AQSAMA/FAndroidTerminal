// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import io.github.aqsama.fandroidterminal.runtime.linux.EnvironmentFiles
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Persist a retryable status even when the installer caller was already cancelled. */
internal suspend fun recoverInstallation(
    latest: LinuxEnvironment,
    failure: Exception,
    files: EnvironmentFiles,
    save: suspend (LinuxEnvironment) -> Unit,
    saveFailed: (LinuxEnvironment, Exception) -> Unit,
) = withContext(NonCancellable) {
    val readiness = withContext(Dispatchers.IO) {
        runCatching {
            val root = files.root(latest.id).toPath()
            Files.isDirectory(root, NOFOLLOW_LINKS) &&
                Files.isRegularFile(root.resolve(".fandroid-ready"), NOFOLLOW_LINKS)
        }
    }
    val status = when {
        readiness.getOrDefault(false) -> latest.copy(
            state = "Ready",
            provisioning = when {
                latest.packagePlan.isBlank() -> latest.provisioning
                latest.provisioning in setOf("Complete", "Skipped") -> latest.provisioning
                failure is CancellationException -> "Cancelled; rootfs ready. Retry or skip packages."
                else -> "Failed; rootfs ready. Retry or edit packages."
            },
        )
        failure is CancellationException -> latest.copy(state = "Cancelled — retry when ready")
        else -> latest.copy(state = "${failure.message ?: "Installation failed"}. Check storage/network and retry.")
    }
    try {
        save(status)
    } catch (error: Exception) {
        saveFailed(status, error)
    }
}
