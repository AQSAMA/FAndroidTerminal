// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.io.*
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.*
import java.nio.file.attribute.BasicFileAttributes

/** Guest absolute links are rooted in rootfs, never resolved against Android /. */
class GuestFiles(private val root: File, private val cancelled: () -> Unit = {}) {
    private val base = root.toPath().toAbsolutePath().normalize()

    data class Entry(val name: String, val directory: Boolean, val link: Boolean, val bytes: Long, val modified: Long)
    fun resolve(path: String, followFinal: Boolean = true): Path {
        require(path.startsWith('/') && path.length <= 4096 && '\u0000' !in path) { "Use an absolute guest path" }
        check(!Files.isSymbolicLink(base)) { "Environment root cannot be a link" }
        val pending = java.util.ArrayDeque(path.split('/').filter { it.isNotEmpty() })
        var current = base
        var links = 0
        while (pending.isNotEmpty()) {
            cancelled()
            val part = pending.removeFirst()
            if (part == ".") continue
            if (part == "..") { require(current != base) { "Path escapes guest root" }; current = current.parent; continue }
            current = current.resolve(part)
            if (Files.isSymbolicLink(current) && (followFinal || pending.isNotEmpty())) {
                check(++links <= 40) { "Symlink loop" }
                val rawLink = Files.readSymbolicLink(current)
                val backing = prootBackingRelative(base, rawLink)
                val link = if (backing != null) Paths.get("/" + backing) else rawLink
                current = if (link.isAbsolute) base else current.parent
                link.toString().split('/').filter { it.isNotEmpty() }.asReversed().forEach { pending.addFirst(it) }
            }
        }
        require(current.startsWith(base)) { "Path escapes guest root" }
        return current
    }
    /** Resolve guest links/dot segments while retaining the guest-root boundary. */
    fun canonicalPath(path: String): String = "/" + resolve("/").relativize(resolve(path)).joinToString("/")
    fun list(path: String): List<Entry> {
        val entries = mutableListOf<Entry>()
        Files.newDirectoryStream(resolve(path)).use { stream ->
            for (p in stream) {
                cancelled(); require(entries.size < 5000) { "Directory exceeds 5,000 entries. Use the terminal to narrow it." }
                val a = Files.readAttributes(p, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                entries += Entry(p.fileName.toString(), a.isDirectory, a.isSymbolicLink, a.size(), a.lastModifiedTime().toMillis())
            }
        }
        entries.sortWith(compareBy<Entry> { !it.directory }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        return entries
    }
    fun read(path: String): String {
        val p = resolve(path)
        require(Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) { "Select a regular text file" }
        val bytes = Files.newInputStream(p, LinkOption.NOFOLLOW_LINKS).use { it.readBytesBounded(1024 * 1024) }
        require(0.toByte() !in bytes) { "Binary file; export it instead" }
        return Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
    }
    fun write(path: String, input: InputStream, overwrite: Boolean = false, limit: Long = 4L * 1024 * 1024 * 1024) {
        val target = resolve(path)
        require(target != base)
        val exists = Files.exists(target, LinkOption.NOFOLLOW_LINKS)
        require(!exists || overwrite) { "Destination exists; confirm overwrite" }
        require(!exists || Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) { "Only regular files can be replaced" }
        val temp = Files.createTempFile(target.parent, ".fandroid-", ".partial")
        try {
            Files.newOutputStream(temp).use { output -> copy(input, output, limit) }
            if (exists) Files.setPosixFilePermissions(temp, Files.getPosixFilePermissions(target, LinkOption.NOFOLLOW_LINKS))
            cancelled()
            if (overwrite) Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            else Files.move(temp, target)
        } finally { Files.deleteIfExists(temp) }
    }
    fun mkdir(path: String) { Files.createDirectory(resolve(path, false)) }
    fun delete(path: String) {
        val p = resolve(path, false); require(p != base) { "Cannot delete guest root" }
        Files.walkFileTree(p, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                cancelled()
                return FileVisitResult.CONTINUE
            }
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                cancelled()
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                cancelled()
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }
    fun transfer(source: String, destination: String, move: Boolean) {
        val src = resolve(source, false); val dst = resolve(destination, false)
        require(src != base && !dst.startsWith(src)) { "Choose a destination outside the source" }
        require(!Files.exists(dst, LinkOption.NOFOLLOW_LINKS)) { "Destination exists. Choose another name." }
        if (move) { cancelled(); Files.move(src, dst); return }
        val temp = Files.createTempDirectory(dst.parent, ".fandroid-copy-")
        try { copyTree(src, temp.resolve("item"), ByteArray(65536)); cancelled(); Files.move(temp.resolve("item"), dst) }
        finally { EnvironmentFiles.deleteStaging(temp.toFile()) }
    }
    private fun copyTree(src: Path, dst: Path, buffer: ByteArray, depth: Int = 0) {
        cancelled(); require(depth < 128) { "Directory nesting exceeds 128" }
        when {
            Files.isSymbolicLink(src) -> Files.createSymbolicLink(dst, Files.readSymbolicLink(src))
            Files.isDirectory(src, LinkOption.NOFOLLOW_LINKS) -> {
                Files.createDirectory(dst)
                Files.newDirectoryStream(src).use { stream -> stream.forEach { copyTree(it, dst.resolve(it.fileName), buffer, depth + 1) } }
                Files.setPosixFilePermissions(dst, Files.getPosixFilePermissions(src))
            }
            Files.isRegularFile(src, LinkOption.NOFOLLOW_LINKS) -> {
                Files.newInputStream(src, LinkOption.NOFOLLOW_LINKS).use { input -> Files.newOutputStream(dst, StandardOpenOption.CREATE_NEW).use { copy(input, it, buffer = buffer) } }
                Files.setPosixFilePermissions(dst, Files.getPosixFilePermissions(src))
            }
            else -> error("Special files cannot be copied")
        }
    }
    fun usage(): Long {
        var bytes = 0L
        Files.walkFileTree(root.toPath(), object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                cancelled()
                return FileVisitResult.CONTINUE
            }
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                cancelled()
                bytes = Math.addExact(bytes, attrs.size())
                return FileVisitResult.CONTINUE
            }
        })
        return bytes
    }
    fun export(path: String, output: OutputStream) {
        val p = resolve(path); require(Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) { "Export selects a regular file" }
        Files.newInputStream(p, LinkOption.NOFOLLOW_LINKS).use { copy(it, output) }
    }
    private fun copy(input: InputStream, output: OutputStream, limit: Long = Long.MAX_VALUE, buffer: ByteArray = ByteArray(65536)) {
        var total = 0L
        while (true) {
            cancelled()
            val n = input.read(buffer)
            if (n < 0) break
            check(n != 0) { "File provider returned no data" }
            require(n <= limit - total) { "File exceeds size limit" }
            output.write(buffer, 0, n)
            total += n
        }
    }
}
internal fun InputStream.readBytesBounded(limit: Int): ByteArray {
    val result = ByteArrayOutputStream(); val buffer = ByteArray(8192)
    while (true) { val n = read(buffer); if (n < 0) break; require(result.size() + n <= limit) { "File exceeds ${limit / 1024} KiB limit" }; result.write(buffer, 0, n) }
    return result.toByteArray()
}

/** PRoot's emulated hardlinks use host-absolute intermediate and backing names. */
internal fun prootBackingRelative(root: Path, target: Path): String? {
    val normalized = target.normalize()
    if (!target.isAbsolute || !normalized.startsWith(root) || !isProotBacking(target.fileName.toString())) return null
    return root.relativize(normalized).toString()
}
internal fun isProotBacking(name: String) = name.startsWith(".l2s.") || name.startsWith(".proot.l2s.")
