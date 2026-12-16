// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.io.*
import java.nio.file.*
import java.nio.file.attribute.PosixFilePermission
import java.util.UUID

/** Versioned streaming backup. Links are entries, never followed. No archive path is resolved through links. */
class EnvironmentBackup(private val files: EnvironmentFiles, private val cancelled: () -> Unit = {}, private val progress: (String) -> Unit = {}) {
    private val maxBytes = 16L * 1024 * 1024 * 1024
    fun export(environment: LinuxEnvironment, output: OutputStream) {
        val root = files.root(environment.id).toPath().toAbsolutePath().normalize()
        require(Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) &&
            Files.isRegularFile(root.resolve(".fandroid-ready"), LinkOption.NOFOLLOW_LINKS)) {
            "Only a complete installed environment can be backed up"
        }
        val buffer = ByteArray(65536)
        val out = DataOutputStream(BufferedOutputStream(output))
        out.writeUTF("FANDROID-BACKUP-3")
        out.writeUTF(environment.distribution); out.writeUTF(environment.release)
        out.writeUTF(environment.name); out.writeUTF(environment.dns); out.writeBoolean(environment.compatibility)
        out.writeUTF(environment.startDirectory); out.writeUTF(environment.shell); out.writeUTF(environment.variables)
        out.writeUTF(environment.provisioning); out.writeUTF(environment.packagePlan)
        out.writeBoolean(environment.inheritShell); out.writeBoolean(environment.inheritDirectory)
        var count = 0; var bytes = 0L
        fun entry(path: Path, depth: Int) {
            cancelled(); require(depth <= 128 && ++count <= 500_000) { "Backup exceeds entry or nesting limit" }
            val relative = root.relativize(path).toString()
            progress("Backing up $relative")
            val attrs = Files.readAttributes(path, java.nio.file.attribute.PosixFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            val link = attrs.isSymbolicLink
            val directory = attrs.isDirectory
            require(link || directory || attrs.isRegularFile) { "Remove special file $relative before backup" }
            val backing = if (link) prootBackingRelative(root, Files.readSymbolicLink(path)) else null
            out.writeByte(if (backing != null) 5 else if (link) 3 else if (directory) 2 else 1); out.writeUTF(relative)
            out.writeInt(if (link) 0 else attrs.permissions().fold(0) { bits, p -> bits or (1 shl p.ordinal) })
            when {
                link -> out.writeUTF(backing ?: Files.readSymbolicLink(path).toString())
                directory -> { Files.newDirectoryStream(path).use { it.forEach { child -> entry(child, depth + 1) } }; out.writeByte(4) }
                else -> {
                    val size = attrs.size(); require(size in 0..(maxBytes - bytes)) { "Backup exceeds 16 GiB" }; bytes += size; out.writeLong(size)
                    Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { input -> transfer(input, out, size, buffer) }
                }
            }
        }
        Files.newDirectoryStream(root).use { it.forEach { p -> entry(p, 1) } }
        out.writeByte(0); out.flush()
    }
    fun restore(input: InputStream, name: String? = null): LinuxEnvironment =
        stage(input, name).use { staged ->
            cancelled()
            staged.publish()
        }

    /** Only newly created, unpublished instance IDs belong to this handle. */
    internal inner class StagedRestore(val environment: LinuxEnvironment, private val instance: File, private val stage: Path) : Closeable {
        private var state = RestoreState.Staged

        fun publish(): LinuxEnvironment {
            check(state == RestoreState.Staged)
            Files.move(stage, files.root(environment.id).toPath(), StandardCopyOption.ATOMIC_MOVE)
            files.save(environment)
            state = RestoreState.Published
            // The durable record is the commit point. Startup can clear a leftover marker.
            File(instance, "restore.pending").delete()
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

    internal fun stage(input: InputStream, name: String? = null): StagedRestore {
        val stream = DataInputStream(BufferedInputStream(input))
        val format = stream.readUTF()
        require(format in listOf("FANDROID-BACKUP-1", "FANDROID-BACKUP-2", "FANDROID-BACKUP-3")) { "Select a supported FAndroidTerminal .fatbackup file" }
        val distribution = if (!format.endsWith("-1")) stream.readUTF() else "debian"
        val release = if (!format.endsWith("-1")) stream.readUTF() else "13.7"
        val originalName = stream.readUTF(); val dns = stream.readUTF(); val compatibility = stream.readBoolean()
        val environment = LinuxEnvironment(UUID.randomUUID().toString(), EnvironmentFiles.validateName(name ?: "${originalName.take(51)} restored"), "Ready", dns, compatibility,
            stream.readUTF(), stream.readUTF(), stream.readUTF(), distribution, release, if (format.endsWith("-3")) stream.readUTF() else "", if (format.endsWith("-3")) stream.readUTF() else "", if (format.endsWith("-3")) stream.readBoolean() else false, if (format.endsWith("-3")) stream.readBoolean() else false).validated()
        val instance = files.instance(environment.id)
        check(instance.mkdir())
        val marker = File(instance, "restore.pending")
        try {
            marker.outputStream().use { it.write(1); it.fd.sync() }
            val stage = Files.createDirectory(instance.toPath().resolve("restore-staging"))
            val buffer = ByteArray(65536)
            var bytes = 0L; var count = 0
            val directoryModes = java.util.ArrayDeque<Pair<Path, Set<PosixFilePermission>>>()
            while (true) {
                cancelled(); val kind = stream.readUnsignedByte()
                if (kind == 0) { require(directoryModes.isEmpty()) { "Unclosed backup directory" }; break }
                if (kind == 4) {
                    require(directoryModes.isNotEmpty()) { "Unexpected directory end" }
                    val (p, mode) = directoryModes.removeLast(); Files.setPosixFilePermissions(p, mode); continue
                }
                require(kind in 1..3 || kind == 5) { "Unknown backup entry type" }
                require( ++count <= 500_000) { "Malformed or oversized backup" }
                val relative = stream.readUTF()
                // The only legal parent is the open directory created by this decoder.
                val parent = directoryModes.peekLast()?.first ?: stage
                val leaf = relative.substringAfterLast('/')
                require(directoryModes.size < 128 && leaf.isNotEmpty() && leaf != "." && leaf != ".." &&
                    '\u0000' !in leaf && !relative.startsWith('/')) { "Unsafe backup path" }
                val target = parent.resolve(leaf)
                require(stage.relativize(target).toString() == relative) { "Backup directory order is invalid" }
                val bits = stream.readInt(); require(bits in 0..511) { "Invalid permissions" }
                val permissions = PosixFilePermission.entries.filter { bits and (1 shl it.ordinal) != 0 }.toSet()
                progress("Restoring $relative")
                when (kind) {
                    3, 5 -> {
                        val link = stream.readUTF(); require(link.isNotEmpty() && '\u0000' !in link)
                        val linkPath = Paths.get(link)
                        if (kind == 5) {
                            require(!linkPath.isAbsolute && linkPath.none { it.toString() in listOf(".", "..") } && isProotBacking(linkPath.fileName.toString())) { "Invalid PRoot backing link" }
                            Files.createSymbolicLink(target, files.root(environment.id).toPath().toAbsolutePath().resolve(linkPath))
                        } else {
                            require(!(linkPath.isAbsolute && isProotBacking(linkPath.fileName.toString()))) { "PRoot backing links must use relocatable entries" }
                            Files.createSymbolicLink(target, linkPath)
                        }
                    }
                    2 -> { Files.createDirectory(target); directoryModes.addLast(target to permissions) }
                    1 -> { val size = stream.readLong(); require(size >= 0 && size <= maxBytes - bytes) { "Backup exceeds 16 GiB" }; bytes += size
                        Files.newOutputStream(target, StandardOpenOption.CREATE_NEW).use { transfer(stream, it, size, buffer) }; Files.setPosixFilePermissions(target, permissions) }
                }
            }
            require(stream.read() == -1) { "Unexpected trailing backup data" }
            require(Files.isRegularFile(stage.resolve(".fandroid-ready"), LinkOption.NOFOLLOW_LINKS)) { "Backup is not a complete installed environment" }
            cancelled()
            return StagedRestore(environment, instance, stage)
        } catch (failure: Throwable) {
            try {
                if (marker.exists()) files.discardRestore(instance)
                else Files.deleteIfExists(instance.toPath())
            } catch (cleanup: Exception) {
                failure.addSuppressed(cleanup)
            }
            throw failure
        }
    }
    private fun transfer(input: InputStream, output: OutputStream, size: Long, buffer: ByteArray) {
        var remaining = size
        while (remaining > 0) { cancelled(); val n = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt()); if (n <= 0) throw EOFException("Backup file is truncated"); output.write(buffer, 0, n); remaining -= n }
    }
}
