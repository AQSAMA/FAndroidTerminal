// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.attribute.PosixFileAttributes
import java.nio.file.attribute.PosixFilePermission
import java.util.ArrayDeque
import java.util.EnumSet
import java.util.UUID

/** A single .fatbackup stream. Reader and writer share the same entry, depth, byte and mode rules. */
internal class EnvironmentArchive(
    private val cancelled: () -> Unit,
    private val progress: (String) -> Unit,
) {
    private val buffer = ByteArray(65536)
    private var remainingEntries = 500_000
    private var remainingBytes = 16L * 1024 * 1024 * 1024

    private fun admit(depth: Int) {
        require(depth in 1..128 && remainingEntries > 0) { "Backup exceeds entry or nesting limit" }
        remainingEntries--
    }

    private fun reserve(size: Long) {
        require(size in 0..remainingBytes) { "Backup exceeds 16 GiB" }
        remainingBytes -= size
    }

    fun write(root: Path, env: LinuxEnvironment, output: OutputStream) {
        cancelled()
        require(Files.isDirectory(root, NOFOLLOW_LINKS) && complete(root)) {
            "Only a complete installed environment can be backed up"
        }
        val out = DataOutputStream(BufferedOutputStream(output))
        out.writeUTF(V3)
        out.writeUTF(env.distribution)
        out.writeUTF(env.release)
        out.writeUTF(env.name)
        out.writeUTF(env.dns)
        out.writeBoolean(env.compatibility)
        out.writeUTF(env.startDirectory)
        out.writeUTF(env.shell)
        out.writeUTF(env.variables)
        out.writeUTF(env.provisioning)
        out.writeUTF(env.packagePlan)
        out.writeBoolean(env.inheritShell)
        out.writeBoolean(env.inheritDirectory)
        writeChildren(out, root, root, "", 1)
        cancelled()
        out.writeByte(END)
        out.flush()
    }

    fun readEnvironment(input: DataInputStream, name: String?): LinuxEnvironment {
        val version = input.readUTF()
        require(version == V1 || version == V2 || version == V3) {
            "Select a supported FAndroidTerminal .fatbackup file"
        }
        val distribution = if (version == V1) "debian" else input.readUTF()
        val release = if (version == V1) "13.7" else input.readUTF()
        val original = input.readUTF()
        val truncated = original.take(51).trimEnd { it.isHighSurrogate() }
        return LinuxEnvironment(
            id = UUID.randomUUID().toString(),
            name = EnvironmentFiles.validateName(name ?: "$truncated restored"),
            state = "Ready",
            distribution = distribution,
            release = release,
            dns = input.readUTF(),
            compatibility = input.readBoolean(),
            startDirectory = input.readUTF(),
            shell = input.readUTF(),
            variables = input.readUTF(),
            provisioning = if (version == V3) input.readUTF() else "",
            packagePlan = if (version == V3) input.readUTF() else "",
            inheritShell = version == V3 && input.readBoolean(),
            inheritDirectory = version == V3 && input.readBoolean(),
        ).validated()
    }

    private fun writeChildren(out: DataOutputStream, root: Path, directory: Path, prefix: String, depth: Int) {
        Files.newDirectoryStream(directory).use { children ->
            for (child in children) {
                cancelled()
                admit(depth)
                val relative = prefix + child.fileName
                progress("Backing up $relative")
                val attrs = Files.readAttributes(child, PosixFileAttributes::class.java, NOFOLLOW_LINKS)
                val link = if (attrs.isSymbolicLink) Files.readSymbolicLink(child) else null
                val backing = if (link == null) null else prootBackingRelative(root, link)
                val kind = when {
                    backing != null -> BACKING
                    link != null -> LINK
                    attrs.isDirectory -> DIRECTORY
                    attrs.isRegularFile -> FILE
                    else -> error("Remove special file $relative before backup")
                }
                out.writeByte(kind)
                out.writeUTF(relative)
                out.writeInt(if (link != null) 0 else attrs.permissions().fold(0) { bits, p -> bits or (1 shl p.ordinal) })
                when (kind) {
                    BACKING -> out.writeUTF(requireNotNull(backing))
                    LINK -> {
                        requireOrdinaryLink(requireNotNull(link))
                        out.writeUTF(link.toString())
                    }
                    DIRECTORY -> {
                        writeChildren(out, root, child, "$relative/", depth + 1)
                        out.writeByte(END_DIRECTORY)
                    }
                    FILE -> {
                        val size = attrs.size()
                        reserve(size)
                        out.writeLong(size)
                        Files.newInputStream(child, NOFOLLOW_LINKS).use { transfer(it, out, size) }
                    }
                }
            }
        }
    }

    private class Directory(val path: Path, val prefix: String, val mode: Set<PosixFilePermission>)

    fun readTree(input: DataInputStream, stage: Path, destination: Path) {
        val directories = ArrayDeque<Directory>()
        while (true) {
            cancelled()
            val kind = input.readUnsignedByte()
            when (kind) {
                END -> break
                END_DIRECTORY -> {
                    val finished = directories.pollLast() ?: throw IllegalArgumentException("Unexpected directory end")
                    Files.setPosixFilePermissions(finished.path, finished.mode)
                    continue
                }
                FILE, DIRECTORY, LINK, BACKING -> admit(directories.size + 1)
                else -> throw IllegalArgumentException("Unknown backup entry type")
            }
            // Only the immediate leaf is resolved. Its parent must already be open and created here.
            val parent = directories.peekLast()
            val prefix = parent?.prefix ?: ""
            val relative = input.readUTF()
            require(relative.startsWith(prefix)) { "Backup directory order is invalid" }
            val leaf = relative.substring(prefix.length)
            require(leaf.isNotEmpty() && leaf != "." && leaf != ".." && '/' !in leaf && '\u0000' !in leaf) {
                "Unsafe backup path"
            }
            val target = (parent?.path ?: stage).resolve(leaf)
            val bits = input.readInt()
            require(bits in 0..511) { "Invalid permissions" }
            progress("Restoring $relative")
            when (kind) {
                LINK, BACKING -> {
                    val link = readLink(input.readUTF(), kind == BACKING, destination)
                    Files.createSymbolicLink(target, link)
                }
                DIRECTORY -> {
                    Files.createDirectory(target)
                    directories.addLast(Directory(target, "$relative/", permissions(bits)))
                }
                FILE -> {
                    val size = input.readLong()
                    reserve(size)
                    Files.newOutputStream(target, CREATE_NEW).use { transfer(input, it, size) }
                    Files.setPosixFilePermissions(target, permissions(bits))
                }
            }
        }
        require(directories.isEmpty()) { "Unclosed backup directory" }
        require(input.read() == -1) { "Unexpected trailing backup data" }
        require(complete(stage)) { "Backup is not a complete installed environment" }
    }

    private fun readLink(value: String, backing: Boolean, destination: Path): Path {
        require(value.isNotEmpty() && '\u0000' !in value)
        val path = Paths.get(value)
        if (!backing) {
            requireOrdinaryLink(path)
            return path
        }
        require(!path.isAbsolute && path.none { it.toString() == "." || it.toString() == ".." } &&
            isProotBacking(path.fileName.toString())) { "Invalid PRoot backing link" }
        return destination.resolve(path)
    }

    private fun requireOrdinaryLink(link: Path) {
        require(!link.isAbsolute || !isProotBacking(link.fileName.toString())) {
            "PRoot backing links must use relocatable entries"
        }
    }

    private fun permissions(bits: Int): Set<PosixFilePermission> =
        PosixFilePermission.entries.filterTo(EnumSet.noneOf(PosixFilePermission::class.java)) {
            bits and (1 shl it.ordinal) != 0
        }

    private fun complete(root: Path) = Files.isRegularFile(root.resolve(".fandroid-ready"), NOFOLLOW_LINKS)

    private fun transfer(input: InputStream, output: OutputStream, size: Long) {
        var remaining = size
        while (remaining > 0) {
            cancelled()
            val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
            if (count <= 0) throw EOFException("Backup file is truncated")
            output.write(buffer, 0, count)
            remaining -= count
        }
    }

    private companion object {
        const val V1 = "FANDROID-BACKUP-1"
        const val V2 = "FANDROID-BACKUP-2"
        const val V3 = "FANDROID-BACKUP-3"
        const val END = 0
        const val FILE = 1
        const val DIRECTORY = 2
        const val LINK = 3
        const val END_DIRECTORY = 4
        const val BACKING = 5
    }
}
