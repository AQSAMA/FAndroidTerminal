// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.BasicFileAttributes
import java.util.ArrayDeque

/** Evaluate components in guest order. Normalizing before expanding a link changes what '..' means. */
internal class GuestPaths(root: File, private val cancelled: () -> Unit) {
    val base: Path = root.toPath().toAbsolutePath().normalize()

    fun resolve(path: String, followFinal: Boolean): Path {
        require(path.startsWith('/') && path.length <= 4096 && '\u0000' !in path) { "Use an absolute guest path" }
        check(Files.isDirectory(base, NOFOLLOW_LINKS)) { "Environment root must be a real directory" }
        val pending = ArrayDeque<Path>()
        fun prepend(parts: Path) {
            for (index in parts.nameCount - 1 downTo 0) pending.addFirst(parts.getName(index))
        }
        prepend(Paths.get(path))
        var current = base
        var hops = 0
        while (pending.isNotEmpty()) {
            cancelled()
            val component = pending.removeFirst()
            when (component.toString()) {
                "." -> continue
                ".." -> {
                    require(current != base) { "Path escapes guest root" }
                    current = current.parent
                    continue
                }
            }
            val candidate = current.resolve(component)
            if (!followFinal && pending.isEmpty()) return candidate
            val attrs = try {
                Files.readAttributes(candidate, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            } catch (_: NoSuchFileException) {
                // A write may address a new file. Other inspection failures are not evidence of absence.
                null
            }
            if (attrs?.isSymbolicLink != true) {
                require(pending.isEmpty() || attrs == null || attrs.isDirectory) { "Not a guest directory" }
                current = candidate
                continue
            }
            check(++hops <= 40) { "Symlink loop" }
            val target = Files.readSymbolicLink(candidate)
            if (target.isAbsolute) current = base
            // Only recognized PRoot host-absolute backing paths are rebased. All other
            // absolute links (including /system and /data) start at guest '/', not host '/'.
            val backing = prootBackingRelative(base, target)
            prepend(if (backing == null) target else Paths.get(backing))
        }
        return current
    }

    /** A trailing dot/parent cannot turn an operation on a link into one on its referent. */
    fun entry(path: String): Path {
        val leaf = path.trimEnd('/').substringAfterLast('/')
        require(leaf.isNotEmpty() && leaf != "." && leaf != "..") { "Select a guest entry, not its parent or root" }
        return resolve(path, followFinal = false)
    }
}

/** PRoot's emulated hardlinks use host-absolute intermediate and backing names. */
internal fun prootBackingRelative(root: Path, target: Path): String? {
    if (!target.isAbsolute || !isProotBacking(target.fileName?.toString() ?: return null)) return null
    val normalized = target.normalize()
    if (!normalized.startsWith(root)) return null
    return root.relativize(normalized).toString()
}

internal fun isProotBacking(name: String) = name.startsWith(".l2s.") || name.startsWith(".proot.l2s.")
