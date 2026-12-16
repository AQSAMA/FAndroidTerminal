// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.SYNC
import java.nio.file.StandardOpenOption.WRITE

/** Owns the lifetime of an unpublished restore. Archive bytes never choose a host identity. */
class EnvironmentBackup(
    private val files: EnvironmentFiles,
    private val cancelled: () -> Unit = {},
    private val progress: (String) -> Unit = {},
) {
    fun export(environment: LinuxEnvironment, output: OutputStream) {
        files.requireAppAccess(listOf(environment.id))
        val root = files.root(environment.id).toPath().toAbsolutePath().normalize()
        EnvironmentArchive(cancelled, progress).write(root, environment, output)
    }

    fun restore(input: InputStream, name: String? = null): LinuxEnvironment =
        stage(input, name).use { staged ->
            cancelled()
            staged.publish()
        }

    internal fun stage(input: InputStream, name: String? = null): StagedRestore {
        cancelled()
        val stream = DataInputStream(BufferedInputStream(input))
        val archive = EnvironmentArchive(cancelled, progress)
        val environment = archive.readEnvironment(stream, name)
        val instance = files.instance(environment.id)
        val marker = instance.toPath().resolve("restore.pending")
        Files.createDirectory(instance.toPath())
        try {
            Files.write(marker, byteArrayOf(1), CREATE_NEW, WRITE, SYNC)
            val stage = Files.createDirectory(instance.toPath().resolve("restore-staging"))
            val destination = files.root(environment.id).toPath().toAbsolutePath().normalize()
            archive.readTree(stream, stage, destination)
            cancelled()
            return StagedRestore(environment, instance, stage)
        } catch (failure: Throwable) {
            try {
                if (Files.isRegularFile(marker, NOFOLLOW_LINKS)) files.discardRestore(instance)
                else Files.deleteIfExists(instance.toPath())
            } catch (cleanup: Exception) {
                failure.addSuppressed(cleanup)
            }
            throw failure
        }
    }

    /** A workspace import verifies all staged bytes before publishing any selected instance. */
    internal inner class StagedRestore(
        val environment: LinuxEnvironment,
        private val instance: File,
        private val stage: Path,
    ) : Closeable {
        private var state = RestoreState.Staged

        fun publish(): LinuxEnvironment {
            check(state == RestoreState.Staged)
            val root = files.root(environment.id).toPath()
            check(Files.notExists(root, NOFOLLOW_LINKS)) { "An installed rootfs already exists" }
            Files.move(stage, root, ATOMIC_MOVE)
            files.save(environment)
            state = RestoreState.Published
            // The durable record is the commit point. Startup can clear a leftover marker.
            instance.resolve("restore.pending").delete()
            return environment
        }

        fun rollback() {
            when (state) {
                RestoreState.Staged -> files.discardRestore(instance)
                RestoreState.Published -> files.deleteInstance(environment.id, EnvironmentFiles::deleteStaging)
                RestoreState.Closed -> return
            }
            state = RestoreState.Closed
        }

        override fun close() {
            if (state == RestoreState.Staged) rollback()
        }
    }

    private enum class RestoreState { Staged, Published, Closed }
}
