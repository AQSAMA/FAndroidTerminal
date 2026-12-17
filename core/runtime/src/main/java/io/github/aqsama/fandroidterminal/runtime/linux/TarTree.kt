// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import io.github.aqsama.fandroidterminal.runtime.linux.SafeTarExtractor.UnsafeArchiveException
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardOpenOption.CREATE_NEW

/**
 * The only filesystem writer used by the tar decoder. Inputs are sanitized relative names.
 * Resolve each existing parent to a real directory before creating the next missing component.
 * In particular, canonicalizing an entire missing path can overlook a dangling link in its prefix.
 */
internal class TarTree(private val root: Path) {
    fun directory(name: String) {
        val target = target(name)
        if (Files.notExists(target, NOFOLLOW_LINKS)) Files.createDirectory(target)
        if (!Files.isDirectory(target, NOFOLLOW_LINKS)) throw UnsafeArchiveException("invalid archive directory")
        applyMode(target, executable = true)
    }

    fun link(name: String, value: String) {
        // Store the link literally, including guest-absolute paths. Never materialize its target here.
        Files.createSymbolicLink(target(name), Paths.get(value))
    }

    fun source(name: String): Path {
        val file = confined(root.resolve(name))
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) throw UnsafeArchiveException("hardlink target is not a regular file")
        return file
    }

    fun write(name: String, executable: Boolean, copy: (OutputStream) -> Unit) {
        val file = target(name)
        // A duplicate leaf must not follow a link, replace a directory, or truncate its hardlink source.
        Files.newOutputStream(file, CREATE_NEW).use(copy)
        applyMode(file, executable)
    }

    private fun target(name: String): Path {
        var parent = root
        var start = 0
        while (true) {
            val separator = name.indexOf('/', start)
            if (separator < 0) return parent.resolve(name.substring(start))
            val child = parent.resolve(name.substring(start, separator))
            parent = when {
                Files.isDirectory(child, NOFOLLOW_LINKS) -> child
                Files.isSymbolicLink(child) -> {
                    val resolved = confined(child)
                    if (!Files.isDirectory(resolved, NOFOLLOW_LINKS)) throw UnsafeArchiveException("invalid archive parent")
                    resolved
                }
                else -> Files.createDirectory(child)
            }
            start = separator + 1
        }
    }

    private fun confined(value: Path): Path {
        val actual = try {
            value.toRealPath()
        } catch (_: IOException) {
            throw UnsafeArchiveException("unresolved link or path escapes the extraction root")
        }
        if (!actual.startsWith(root)) throw UnsafeArchiveException("resolved path escapes the extraction root")
        return actual
    }

    private fun applyMode(path: Path, executable: Boolean) {
        val file = path.toFile()
        file.setReadable(true, false)
        file.setWritable(true, true)
        file.setExecutable(executable, false)
    }
}
