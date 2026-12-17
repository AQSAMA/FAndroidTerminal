// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.file.FileVisitResult
import java.nio.file.FileVisitResult.CONTINUE
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.attribute.BasicFileAttributes

/** The service holds admission for this guest throughout each operation, including reads. */
class GuestFiles(root: File, private val cancelled: () -> Unit = {}) {
    private val paths = GuestPaths(root, cancelled)

    data class Entry(val name: String, val directory: Boolean, val link: Boolean, val bytes: Long, val modified: Long)

    fun resolve(path: String, followFinal: Boolean = true): Path = paths.resolve(path, followFinal)

    fun canonicalPath(path: String): String = "/" + paths.base.relativize(resolve(path)).toString()

    fun list(path: String): List<Entry> {
        val entries = mutableListOf<Entry>()
        Files.newDirectoryStream(resolve(path)).use { stream ->
            for (child in stream) {
                cancelled()
                require(entries.size < 5000) { "Directory exceeds 5,000 entries. Use the terminal to narrow it." }
                val attrs = Files.readAttributes(child, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                entries += Entry(
                    child.fileName.toString(), attrs.isDirectory, attrs.isSymbolicLink,
                    attrs.size(), attrs.lastModifiedTime().toMillis(),
                )
            }
        }
        entries.sortWith(compareBy<Entry> { !it.directory }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        return entries
    }

    private fun openRegular(path: String, message: String): InputStream {
        val file = resolve(path)
        require(Files.isRegularFile(file, NOFOLLOW_LINKS)) { message }
        return Files.newInputStream(file, NOFOLLOW_LINKS)
    }

    fun read(path: String): String {
        val bytes = openRegular(path, "Select a regular text file").use { it.readBytesBounded(1024 * 1024, cancelled) }
        require(0.toByte() !in bytes) { "Binary file; export it instead" }
        // A strict decoder prevents an editor save from replacing malformed input with U+FFFD.
        return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    }

    fun export(path: String, output: OutputStream) {
        openRegular(path, "Export selects a regular file").use { it.copyBounded(output, cancelled) }
    }

    fun write(path: String, input: InputStream, overwrite: Boolean = false, limit: Long = 4L * 1024 * 1024 * 1024) {
        require(limit >= 0)
        val target = resolve(path)
        require(target != paths.base) { "Cannot replace guest root" }
        val exists = Files.exists(target, NOFOLLOW_LINKS)
        require(!exists || overwrite) { "Destination exists; confirm overwrite" }
        require(!exists || Files.isRegularFile(target, NOFOLLOW_LINKS)) { "Only regular files can be replaced" }
        val temporary = Files.createTempFile(target.parent, ".fandroid-", ".partial")
        try {
            Files.newOutputStream(temporary, NOFOLLOW_LINKS).use { input.copyBounded(it, cancelled, limit) }
            if (exists) preservePermissions(target, temporary)
            cancelled()
            if (exists) Files.move(temporary, target, ATOMIC_MOVE, REPLACE_EXISTING)
            else Files.move(temporary, target)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    fun mkdir(path: String) { Files.createDirectory(paths.entry(path)) }

    fun delete(path: String) {
        Files.walkFileTree(paths.entry(path), object : GuestVisitor() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes) = remove(file)
            override fun postVisitDirectory(dir: Path, exc: IOException?) = remove(dir, exc)

            private fun remove(path: Path, error: IOException? = null): FileVisitResult {
                if (error != null) throw error
                cancelled()
                Files.delete(path)
                return CONTINUE
            }
        })
    }

    fun transfer(source: String, destination: String, move: Boolean) {
        val src = paths.entry(source)
        val dst = paths.entry(destination)
        require(!dst.startsWith(src)) { "Choose a destination outside the source" }
        require(Files.notExists(dst, NOFOLLOW_LINKS)) { "Destination exists. Choose another name." }
        if (move) {
            cancelled()
            Files.move(src, dst)
            return
        }
        val staging = Files.createTempDirectory(dst.parent, ".fandroid-copy-")
        try {
            val item = staging.resolve("item")
            Files.walkFileTree(src, emptySet(), 128, CopyVisitor(src, item))
            cancelled()
            Files.move(item, dst)
        } finally {
            EnvironmentFiles.deleteStaging(staging.toFile())
        }
    }

    fun usage(): Long {
        var bytes = 0L
        Files.walkFileTree(resolve("/"), object : GuestVisitor() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                cancelled()
                bytes = Math.addExact(bytes, attrs.size())
                return CONTINUE
            }
        })
        return bytes
    }

    private open inner class GuestVisitor : SimpleFileVisitor<Path>() {
        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
            cancelled()
            return CONTINUE
        }
    }

    /** One operation buffer, no link following, permissions applied after populating each directory. */
    private inner class CopyVisitor(private val src: Path, private val dst: Path) : GuestVisitor() {
        private val buffer = ByteArray(65536)
        private fun target(path: Path) = dst.resolve(src.relativize(path))

        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
            super.preVisitDirectory(dir, attrs)
            Files.createDirectory(target(dir))
            return CONTINUE
        }

        override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
            if (exc != null) throw exc
            cancelled()
            preservePermissions(dir, target(dir))
            return CONTINUE
        }

        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            cancelled()
            // At maxDepth walkFileTree reports a directory as a leaf. Do not silently truncate the copy.
            require(!attrs.isDirectory && (file == src || src.relativize(file).nameCount < 128)) {
                "Directory nesting exceeds 128"
            }
            val dest = target(file)
            when {
                attrs.isSymbolicLink -> Files.createSymbolicLink(dest, Files.readSymbolicLink(file))
                attrs.isRegularFile -> {
                    Files.newInputStream(file, NOFOLLOW_LINKS).use { input ->
                        Files.newOutputStream(dest, CREATE_NEW).use { input.copyBounded(it, cancelled, buffer = buffer) }
                    }
                    preservePermissions(file, dest)
                }
                else -> error("Special files cannot be copied")
            }
            return CONTINUE
        }
    }

    private fun preservePermissions(source: Path, target: Path) {
        Files.setPosixFilePermissions(target, Files.getPosixFilePermissions(source, NOFOLLOW_LINKS))
    }
}

private fun InputStream.copyBounded(
    output: OutputStream,
    cancelled: () -> Unit,
    limit: Long = Long.MAX_VALUE,
    buffer: ByteArray = ByteArray(65536),
) {
    var remaining = limit
    while (true) {
        cancelled()
        // Probe at most one byte beyond the limit, even for streaming document providers.
        val request = if (remaining < buffer.size) remaining.toInt() + 1 else buffer.size
        val count = read(buffer, 0, request)
        if (count < 0) return
        check(count > 0) { "File provider returned no data" }
        require(count <= remaining) { "File exceeds size limit" }
        output.write(buffer, 0, count)
        remaining -= count
    }
}

internal fun InputStream.readBytesBounded(limit: Int): ByteArray = readBytesBounded(limit) {}

private fun InputStream.readBytesBounded(limit: Int, cancelled: () -> Unit): ByteArray {
    require(limit >= 0)
    val result = ByteArrayOutputStream()
    copyBounded(result, cancelled, limit.toLong(), ByteArray(8192))
    return result.toByteArray()
}
