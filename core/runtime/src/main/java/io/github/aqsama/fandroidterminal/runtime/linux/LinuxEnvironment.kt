// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import io.github.aqsama.fandroidterminal.runtime.ShellSpec
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.channels.FileChannel
import java.nio.channels.Channels
import java.util.Properties
import java.util.UUID

/** Instances own their entire mutable rootfs, including /root. Sessions only borrow it. */
data class LinuxEnvironment(
    val id: String,
    val name: String,
    val state: String = "Not installed",
    val dns: String = "1.1.1.1",
    val compatibility: Boolean = true,
    val startDirectory: String = "/root",
    val shell: String = "/bin/bash",
    val variables: String = "",
    val distribution: String = "debian",
    val release: String = "13.7",
    val provisioning: String = "",
    val packagePlan: String = "",
    val inheritShell: Boolean = false,
    val inheritDirectory: Boolean = false,
) {
    val ready: Boolean get() = state == "Ready"
    fun validated(): LinuxEnvironment {
        LinuxImages.get(distribution)
        require(release.matches(Regex("[A-Za-z0-9._-]{1,40}"))) { "Invalid distribution release" }
        EnvironmentFiles.validateName(name); EnvironmentFiles.validateDns(dns)
        listOf(startDirectory, shell).forEach { require(it.startsWith('/') && it.length <= 4096 && it.none(Char::isISOControl)) { "Shell and starting directory must be absolute guest paths" } }
        require(variables.length <= 16384) { "Environment variables exceed 16 KiB" }
        guestVariables()
        return this
    }
    fun guestVariables(): List<String> = variables.lines().filter { it.isNotBlank() }.map {
        val key = it.substringBefore('=')
        require('=' in it && key.matches(Regex("[A-Za-z_][A-Za-z0-9_]*")) && !key.startsWith("LD_") && !key.startsWith("PROOT_") && key !in setOf("PATH", "HOME", "SHELL", "TMPDIR") && it.none(Char::isISOControl)) { "Use KEY=value per line; loader, PRoot and core shell variables are reserved" }
        it
    }
}

class EnvironmentFiles(val directory: File) {
    init {
        if (!Files.exists(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) directory.mkdirs()
        check(Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) { "Environment storage must be a directory" }
    }
    fun instance(id: String): File {
        require(UUID.fromString(id).toString() == id)
        return File(directory, id).also {
            check(!Files.isSymbolicLink(it.toPath())) { "Environment instance cannot be a link" }
        }
    }
    fun root(id: String) = File(instance(id), "rootfs")
    fun requireAppAccess(ids: Collection<String>) {
        check(ids.all { Files.notExists(File(instance(it), "root-access.pending").toPath(), LinkOption.NOFOLLOW_LINKS) }) {
            "Root-chroot is running, cleaning up, or needs ownership recovery in Working mode. User files are protected."
        }
    }
    fun save(environment: LinuxEnvironment) {
        val dir = instance(environment.id).apply { check(isDirectory || mkdirs()) }
        val properties = Properties().apply {
            setProperty("inheritShell", environment.inheritShell.toString()); setProperty("inheritDirectory", environment.inheritDirectory.toString())
            setProperty("provisioning", environment.provisioning); setProperty("packagePlan", environment.packagePlan)
            setProperty("distribution", environment.distribution); setProperty("release", environment.release)
            setProperty("name", environment.name); setProperty("state", environment.state)
            setProperty("startDirectory", environment.startDirectory); setProperty("shell", environment.shell); setProperty("variables", environment.variables)
            setProperty("dns", environment.dns); setProperty("compatibility", environment.compatibility.toString())
        }
        val temporary = Files.createTempFile(dir.toPath(), "record-", ".tmp")
        try {
            FileChannel.open(temporary, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS).use { channel ->
                properties.store(Channels.newOutputStream(channel), "FAndroidTerminal environment")
                channel.force(true)
            }
            Files.move(temporary, dir.toPath().resolve("record.properties"),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    /** Keep the recovery marker until the last payload has gone, even after a second interruption. */
    internal fun discardRestore(dir: File) {
        check(dir == instance(dir.name))
        val marker = File(dir, "restore.pending")
        check(Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS))
        check(Files.notExists(File(dir, "record.properties").toPath(), LinkOption.NOFOLLOW_LINKS))
        val entries = dir.listFiles() ?: error("Cannot inspect restore staging")
        for (entry in entries) if (entry != marker) deleteStaging(entry)
        Files.delete(marker.toPath())
        Files.delete(dir.toPath())
    }

    /** Only a real pending marker and a confirmed absent record authorize deleting staging. */
    fun recoverRestores() {
        val entries = directory.listFiles() ?: error("Cannot inspect environment storage")
        for (dir in entries) {
            if (!Files.isDirectory(dir.toPath(), LinkOption.NOFOLLOW_LINKS) || runCatching { instance(dir.name) }.isFailure) continue
            val marker = dir.toPath().resolve("restore.pending")
            if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)) continue
            val record = dir.toPath().resolve("record.properties")
            when {
                Files.isRegularFile(record, LinkOption.NOFOLLOW_LINKS) -> Files.deleteIfExists(marker)
                Files.notExists(record, LinkOption.NOFOLLOW_LINKS) -> discardRestore(dir)
            }
        }
    }
    fun load(): List<LinuxEnvironment> = (directory.listFiles() ?: error("Cannot read environment storage")).mapNotNull { dir ->
        if (runCatching { instance(dir.name) }.isFailure) return@mapNotNull null
        val record = File(dir, "record.properties")
        if (!Files.isRegularFile(record.toPath(), LinkOption.NOFOLLOW_LINKS)) return@mapNotNull null
        val p = Properties().apply { record.inputStream().use { load(it) } }
        val state = p.getProperty("state", "Interrupted")
        val interrupted = state == "Installing" || state.startsWith("Interrupted")
        val recovered = interrupted && Files.isDirectory(root(dir.name).toPath(), LinkOption.NOFOLLOW_LINKS) &&
            Files.isRegularFile(root(dir.name).toPath().resolve(".fandroid-ready"), LinkOption.NOFOLLOW_LINKS)
        LinuxEnvironment(dir.name, p.getProperty("name", "Debian"),
            when { recovered -> "Ready"; state == "Installing" -> "Interrupted — retry installation"; else -> state },
            p.getProperty("dns", "1.1.1.1"), p.getProperty("compatibility", "true").toBoolean(), p.getProperty("startDirectory", "/root"), p.getProperty("shell", "/bin/bash"), p.getProperty("variables", ""), p.getProperty("distribution", "debian"), p.getProperty("release", "13.7"), p.getProperty("provisioning", ""), p.getProperty("packagePlan", ""), p.getProperty("inheritShell", "false").toBoolean(), p.getProperty("inheritDirectory", "false").toBoolean())
    }.sortedBy { it.name }

    /** Keep the durable tombstone until every potentially large payload is gone. */
    fun deleteInstance(id: String, deletePayload: (File) -> Unit = ::deleteTree) {
        val dir = instance(id)
        dir.listFiles()?.filter { it.name != "record.properties" }?.forEach(deletePayload)
            ?: error("Cannot read environment for deletion")
        Files.deleteIfExists(File(dir, "record.properties").toPath())
        Files.deleteIfExists(dir.toPath())
    }

    companion object {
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
        internal fun deleteStaging(file: File) = deleteTree(file, unpublished = true)

        private fun deleteTree(file: File, unpublished: Boolean) {
            // Iterative postorder avoids recursive stack growth and holds no directory handles.
            val pending = java.util.ArrayDeque<Pair<File, Boolean>>()
            pending.addLast(file to false)
            while (pending.isNotEmpty()) {
                val (entry, visited) = pending.removeLast()
                if (visited || !Files.isDirectory(entry.toPath(), LinkOption.NOFOLLOW_LINKS)) {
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

object DebianImage {
    const val id = "debian-13.7-20261005-arm64"
    const val url = "https://github.com/scarif-labs/horus/releases/download/rootfs-debian-13.7-20261005/debian-trixie-slim-13.7-arm64.tar.xz"
    const val sha256 = "c4a40504d8eddd7d47125d129296352d3758b1d0ce958bd517b44631aee74eb5"
    const val bytes = 17_386_584L
}

/** Original launcher informed by Horus/Rikkahub/Kelivo. No Termux prefix or shell wrapper. */
object LinuxLaunch {
    fun prepareIntegration(root: File, shared: Boolean) {
        check(!Files.isSymbolicLink(root.toPath())) { "Environment root cannot be a link" }
        (listOf("system", "apex", "vendor", "android", "android/system") + if (shared) listOf("shared") else emptyList()).forEach { path ->
            val target = File(root, path).toPath()
            check(!Files.isSymbolicLink(target)) { "Integration mount target must not be a link: $path" }
            if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(target)
            check(Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) { "Integration mount target is not a directory: $path" }
        }
    }
    fun specification(nativeDir: File, root: File, temporary: File, environment: LinuxEnvironment,
                      command: List<String> = listOf(environment.shell, "-l"), shared: File? = null): ShellSpec {
        environment.validated()
        val proot = File(nativeDir, "libproot.so")
        val loader = File(nativeDir, "libproot_loader.so")
        check(proot.canExecute() && loader.canExecute()) { "Packaged ARM64 runtime is unavailable. Install the ARM64 APK." }
        prepareIntegration(root, shared != null)
        check(temporary.isDirectory || temporary.mkdirs())
        val argv = buildList {
            addAll(listOf(proot.path, "--root-id", "--link2symlink", "--kill-on-exit",
                "-r", root.path, "-w", environment.startDirectory))
            val binds = listOf("/system:/system", "/apex:/apex", "/vendor:/vendor", "/system:/android/system",
                "/dev", "/proc", "/sys", "/dev/urandom:/dev/random")
            for (bind in binds) addAll(listOf("-b", bind))
            if (shared != null) addAll(listOf("-b", "${shared.path}:/shared"))
            addAll(listOf("/usr/bin/env", "-i", "HOME=/root", "USER=root", "LOGNAME=root", "SHELL=${environment.shell}",
                "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
                "LANG=C.UTF-8", "LC_ALL=C.UTF-8", "TERM=xterm-256color", "COLORTERM=truecolor", "TMPDIR=/tmp"))
            addAll(environment.guestVariables())
            addAll(command)
        }
        val host = mutableMapOf("PROOT_LOADER" to loader.path, "PROOT_TMP_DIR" to temporary.path,
            "TMPDIR" to temporary.path, "PATH" to "/system/bin", "ANDROID_ROOT" to "/system",
            "ANDROID_DATA" to "/data")
        if (environment.compatibility) host["PROOT_NO_SECCOMP"] = "1"
        return ShellSpec(proot.path, argv, root.parentFile!!.path, host)
    }
}
