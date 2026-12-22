// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import io.github.aqsama.fandroidterminal.runtime.linux.EnvironmentFiles
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * All writes run on the single admitted IO worker. Publish in the same turn as a
 * durable record change: cancellation on the way back to Main cannot undo a commit.
 */
internal class EnvironmentRecords(val files: EnvironmentFiles) {
    private val current = MutableStateFlow<List<LinuxEnvironment>>(emptyList())
    val environments = current.asStateFlow()

    fun open(cache: File) {
        cache.listFiles().orEmpty().forEach { file ->
            val partial = file.name.endsWith(".partial") &&
                (file.name.startsWith("clone-") || file.name.startsWith("backup-bundle-"))
            if (partial) Files.deleteIfExists(file.toPath())
        }
        files.recoverRestores()
        reload()
    }

    fun reload() {
        // Storage alone decides if the installer reached atomic rootfs promotion.
        current.value = files.load().map { guest ->
            when {
                !guest.ready || guest.packagePlan.isBlank() -> guest
                guest.provisioning == "Installing packages" -> guest.copy(provisioning = PACKAGE_FAILED)
                guest.provisioning.isBlank() -> guest.copy(provisioning = "Pending")
                else -> guest
            }
        }
    }

    fun get(id: String): LinuxEnvironment = current.value.firstOrNull { it.id == id }
        ?: error("Environment is busy or unavailable")

    fun publish(guest: LinuxEnvironment) {
        current.value = (current.value.filterNot { it.id == guest.id } + guest).sortedBy { it.name }
    }

    fun save(guest: LinuxEnvironment) {
        files.save(guest)
        publish(guest)
    }

    fun delete(guest: LinuxEnvironment, cancel: () -> Unit) {
        cancel()
        // If this write fails the original environment remains untouched.
        save(guest.copy(state = "Deleting"))
        try {
            files.deleteInstance(guest.id) { payload ->
                EnvironmentFiles.deleteTree(payload, cancel)
            }
        } catch (failure: Exception) {
            val incomplete = guest.copy(state = "Deletion incomplete: ${operationOutcome(failure)}. Retry delete.")
            try {
                save(incomplete)
            } catch (saveError: Exception) {
                publish(incomplete)
                saveError.addSuppressed(failure)
                throw saveError
            }
            throw failure
        }
        current.value = current.value.filterNot { it.id == guest.id }
    }

    /**
     * The guest is already installed. Package failure is retryable, not installation
     * failure. Commit the status before propagating the real result to the caller.
     */
    fun provision(
        guest: LinuxEnvironment,
        resolveDefaults: (LinuxEnvironment) -> LinuxEnvironment,
        run: () -> Unit,
    ) {
        check(guest.ready)
        save(guest.copy(provisioning = "Installing packages"))
        val failure = try {
            run()
            null
        } catch (error: Exception) {
            error
        }
        val status = when (failure) {
            null -> "Complete"
            is CancellationException -> PACKAGE_CANCELLED
            else -> PACKAGE_FAILED
        }
        var result = guest.copy(provisioning = status)
        try {
            result = resolveDefaults(result)
            save(result)
        } catch (saveError: Exception) {
            // Do not leave a finished job stuck at "Installing packages" in the UI.
            publish(result)
            if (failure != null && failure !== saveError) saveError.addSuppressed(failure)
            throw saveError
        }
        if (failure != null) throw failure
    }
}

internal const val PACKAGE_CANCELLED = "Cancelled; rootfs ready. Retry or skip packages."
internal const val PACKAGE_FAILED = "Failed; rootfs ready. Retry or edit packages."
