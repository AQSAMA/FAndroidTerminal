// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.io.File
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.util.Properties
import java.util.UUID

/** One canonical UUID directory per instance. Neither enumeration nor recovery follows guest links. */
class EnvironmentFiles(val directory: File) {
    init {
        val base = directory.toPath()
        if (Files.notExists(base, NOFOLLOW_LINKS)) Files.createDirectories(base)
        check(Files.isDirectory(base, NOFOLLOW_LINKS)) { "Environment storage must be a directory" }
    }

    fun instance(id: String): File {
        require(isInstanceId(id)) { "Invalid environment id" }
        val dir = directory.resolve(id)
        check(!Files.isSymbolicLink(dir.toPath())) { "Environment instance cannot be a link" }
        return dir
    }

    fun root(id: String) = instance(id).resolve("rootfs")

    private fun instances(): List<File> {
        val dirs = directory.listFiles() ?: error("Cannot inspect environment storage")
        return dirs.filter { isInstanceId(it.name) && Files.isDirectory(it.toPath(), NOFOLLOW_LINKS) }
    }

    private fun appAccessible(dir: File) = Files.notExists(dir.toPath().resolve("root-access.pending"), NOFOLLOW_LINKS)

    fun requireAppAccess(ids: Collection<String>) {
        check(ids.all { appAccessible(instance(it)) }) {
            "Root-chroot is running, cleaning up, or needs ownership recovery in Working mode. User files are protected."
        }
    }

    fun save(environment: LinuxEnvironment) {
        val dir = instance(environment.id).toPath()
        if (Files.notExists(dir, NOFOLLOW_LINKS)) Files.createDirectory(dir)
        check(Files.isDirectory(dir, NOFOLLOW_LINKS)) { "Invalid environment storage" }
        val temporary = Files.createTempFile(dir, "record-", ".tmp")
        try {
            FileChannel.open(temporary, WRITE, NOFOLLOW_LINKS).use { channel ->
                record(environment).store(Channels.newOutputStream(channel), "FAndroidTerminal environment")
                channel.force(true)
            }
            Files.move(temporary, dir.resolve(RECORD), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    fun load(): List<LinuxEnvironment> = instances().mapNotNull { dir ->
        val path = dir.toPath().resolve(RECORD)
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) return@mapNotNull null
        val properties = Properties()
        Files.newInputStream(path, NOFOLLOW_LINKS).use { properties.load(it) }
        val state = properties.getProperty("state", "Interrupted")
        properties.environment(dir.name, recoveredState(dir.toPath().resolve("rootfs"), state))
    }.sortedBy { it.name }

    private fun recoveredState(root: Path, state: String): String {
        if (state != "Installing" && !state.startsWith("Interrupted")) return state
        if (Files.isDirectory(root, NOFOLLOW_LINKS) &&
            Files.isRegularFile(root.resolve(".fandroid-ready"), NOFOLLOW_LINKS)) return "Ready"
        return if (state == "Installing") "Interrupted — retry installation" else state
    }

    /** A record is the commit point; an indeterminate record or root-owner marker is never disposable. */
    fun recoverRestores() {
        for (dir in instances()) {
            val marker = dir.toPath().resolve(RESTORE)
            if (!Files.isRegularFile(marker, NOFOLLOW_LINKS) || !appAccessible(dir)) continue
            val record = dir.toPath().resolve(RECORD)
            when {
                Files.isRegularFile(record, NOFOLLOW_LINKS) -> Files.deleteIfExists(marker)
                Files.notExists(record, NOFOLLOW_LINKS) -> discardRestore(dir)
            }
        }
    }

    internal fun discardRestore(dir: File) {
        check(dir == instance(dir.name) && appAccessible(dir))
        check(Files.isRegularFile(dir.toPath().resolve(RESTORE), NOFOLLOW_LINKS))
        check(Files.notExists(dir.toPath().resolve(RECORD), NOFOLLOW_LINKS))
        removePayload(dir, RESTORE, ::deleteStaging)
    }

    fun deleteInstance(id: String, deletePayload: (File) -> Unit = ::deleteTree) {
        requireAppAccess(listOf(id))
        removePayload(instance(id), RECORD, deletePayload)
    }

    /** Keep the evidence needed to retry a failed deletion until the last payload is gone. */
    private fun removePayload(dir: File, marker: String, delete: (File) -> Unit) {
        val entries = dir.listFiles() ?: error("Cannot read environment for deletion")
        for (entry in entries) if (entry.name != marker) delete(entry)
        Files.deleteIfExists(dir.toPath().resolve(marker))
        Files.deleteIfExists(dir.toPath())
    }

    companion object {
        private const val RECORD = "record.properties"
        private const val RESTORE = "restore.pending"

        private fun isInstanceId(value: String): Boolean = try {
            value.length == 36 && UUID.fromString(value).toString() == value
        } catch (_: IllegalArgumentException) {
            false
        }

        fun validateName(name: String): String = name.trim().also {
            require(it.isNotEmpty() && it.length <= 60 && it.none { c -> c.isISOControl() }) { "Use a name of 1–60 characters" }
        }
        fun validateDns(dns: String): String = dns.trim().also {
            val parts = it.split('.')
            require(parts.size == 4 && parts.all { part ->
                part.length in 1..3 && part.all { c -> c in '0'..'9' } && part.toInt() <= 255
            }) { "Enter an IPv4 DNS address" }
        }
        /** Never traverse guest-created symlinks while deleting app-owned trees. */
        fun deleteTree(file: File) = deleteTree(file, unpublished = false)
        fun deleteTree(file: File, cancel: () -> Unit) = deleteTree(file, unpublished = false, cancel = cancel)
        internal fun deleteStaging(file: File) = deleteTree(file, unpublished = true)

        private fun deleteTree(file: File, unpublished: Boolean, cancel: () -> Unit = {}) {
            // Iterative postorder avoids recursive stack growth and holds no directory handles.
            val pending = java.util.ArrayDeque<Pair<File, Boolean>>()
            pending.addLast(file to false)
            while (pending.isNotEmpty()) {
                cancel()
                val (entry, visited) = pending.removeLast()
                if (visited || !Files.isDirectory(entry.toPath(), NOFOLLOW_LINKS)) {
                    Files.deleteIfExists(entry.toPath())
                    continue
                }
                if (unpublished) {
                    // Repair only our disposable staging, never the modes of live guest files.
                    if (!entry.canRead()) entry.setReadable(true, true)
                    if (!entry.canWrite()) entry.setWritable(true, true)
                    if (!entry.canExecute()) entry.setExecutable(true, true)
                }
                val children = entry.listFiles() ?: error("Cannot read directory for deletion")
                pending.addLast(entry to true)
                for (child in children) pending.addLast(child to false)
            }
        }
    }
}

private fun record(env: LinuxEnvironment) = Properties().apply {
    setProperty("name", env.name)
    setProperty("state", env.state)
    setProperty("distribution", env.distribution)
    setProperty("release", env.release)
    setProperty("dns", env.dns)
    setProperty("compatibility", env.compatibility.toString())
    setProperty("startDirectory", env.startDirectory)
    setProperty("shell", env.shell)
    setProperty("variables", env.variables)
    setProperty("provisioning", env.provisioning)
    setProperty("packagePlan", env.packagePlan)
    setProperty("inheritShell", env.inheritShell.toString())
    setProperty("inheritDirectory", env.inheritDirectory.toString())
}

/** Missing fields belong to legacy records, not to whichever image happens to be current. */
private fun Properties.environment(id: String, state: String) = LinuxEnvironment(
    id = id,
    name = getProperty("name", "Debian"),
    state = state,
    distribution = getProperty("distribution", "debian"),
    release = getProperty("release", "13.7"),
    dns = getProperty("dns", "1.1.1.1"),
    compatibility = getProperty("compatibility", "true").toBoolean(),
    startDirectory = getProperty("startDirectory", "/root"),
    shell = getProperty("shell", "/bin/bash"),
    variables = getProperty("variables", ""),
    provisioning = getProperty("provisioning", ""),
    packagePlan = getProperty("packagePlan", ""),
    inheritShell = getProperty("inheritShell", "false").toBoolean(),
    inheritDirectory = getProperty("inheritDirectory", "false").toBoolean(),
)
