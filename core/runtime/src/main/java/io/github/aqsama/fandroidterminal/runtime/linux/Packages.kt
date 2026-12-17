// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import io.github.aqsama.fandroidterminal.runtime.ShellSpec
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

data class GuestPackage(val name: String, val installed: String?, val candidate: String?, val architecture: String, val repository: String, val updateAvailable: Boolean = false, val description: String = "", val installedBytes: Long? = null, val downloadBytes: Long? = null, val candidateInstalledBytes: Long? = null)

/** Parsers consume machine command output, never terminal cells. Versions remain distribution-local. */
object PackageMetadata {
    private val separator = Regex("[\\s,]+")
    private val qualifiedName = Regex("[a-z0-9][a-z0-9+._-]*(:[a-z0-9_-]+)?")
    private val packageName = Regex("[a-z0-9][a-z0-9+._-]*")
    private val apkVersion = Regex("^([a-z0-9][a-z0-9+._-]*)-([0-9]\\S*)(?:\\s+- (.*))?")
    private val apkUpdate = Regex("^([a-z0-9][a-z0-9+._-]*)-[0-9]\\S*\\s+<")

    fun names(text: String): List<String> = parseNames(sequenceOf(text))
    fun importNames(text: String): List<String> = parseNames(text.lineSequence().map { it.substringBefore('\t') })

    private fun parseNames(lines: Sequence<String>): List<String> {
        val selection = linkedSetOf<String>()
        for (line in lines) for (name in separator.splitToSequence(line)) {
            if (name.isBlank()) continue
            require(name.length <= 180 && qualifiedName.matches(name)) { "Use package names only, separated by spaces or commas" }
            selection.add(name)
            require(selection.size <= 100) { "Select at most 100 packages" }
        }
        return selection.toList()
    }

    /** apt list emits name/suite version architecture, followed by optional status text. */
    private inline fun aptRows(text: String, emit: (String, String, String, String, Boolean) -> Unit) {
        for (line in text.lineSequence()) {
            val slash = line.indexOf('/')
            if (slash <= 0) continue
            val name = line.substring(0, slash).trimStart()
            if (!packageName.matches(name)) continue
            var cursor = slash + 1
            while (cursor < line.length && !line[cursor].isWhitespace()) cursor++
            val suite = line.substring(slash + 1, cursor)
            while (cursor < line.length && line[cursor].isWhitespace()) cursor++
            val versionStart = cursor
            while (cursor < line.length && !line[cursor].isWhitespace()) cursor++
            val version = line.substring(versionStart, cursor)
            while (cursor < line.length && line[cursor].isWhitespace()) cursor++
            val archStart = cursor
            while (cursor < line.length && !line[cursor].isWhitespace()) cursor++
            if (archStart == cursor) continue
            emit(name, version, line.substring(archStart, cursor), suite, line.indexOf("[upgradable from:", cursor) >= 0)
        }
    }

    fun apt(available: String, installed: String, descriptions: String = "", sizes: String = ""): List<GuestPackage> {
        val summaries = HashMap<String, String>()
        for (line in descriptions.lineSequence()) {
            val split = line.indexOf(" - ")
            if (split > 0) summaries[line.substring(0, split)] = line.substring(split + 3).take(1000)
        }
        val installedSizes = HashMap<String, Long>()
        for (line in sizes.lineSequence()) {
            val fields = line.split('\t')
            if (fields.size < 3) continue
            val kib = fields[2].toLongOrNull() ?: continue
            if (kib in 0..Long.MAX_VALUE / 1024) installedSizes[fields[0] + ":" + fields[1]] = kib * 1024
        }
        val local = linkedMapOf<String, GuestPackage>()
        aptRows(installed) { name, version, arch, suite, _ ->
            val key = "$name:$arch"
            local[key] = GuestPackage(name, version, null, arch, suite,
                description = summaries[key] ?: summaries[name].orEmpty(), installedBytes = installedSizes[key])
        }
        val rows = ArrayList<GuestPackage>()
        val seen = HashSet<String>()
        aptRows(available) { name, version, arch, suite, upgrade ->
            val key = "$name:$arch"
            if (seen.add(key)) {
                val installedRow = local.remove(key)
                rows.add(GuestPackage(name, installedRow?.installed, version, arch, suite, upgrade,
                    summaries[key] ?: summaries[name].orEmpty(), installedRow?.installedBytes))
            }
        }
        rows.addAll(local.values)
        return rows
    }

    /** Ignore file lists and checksums in /lib/apk/db/installed rather than retaining every line. */
    fun apk(available: String, installed: String, architecture: String, updates: String = "", metadata: String = ""): List<GuestPackage> {
        val local = linkedMapOf<String, String>()
        val remote = linkedMapOf<String, String>()
        val descriptions = HashMap<String, String>()
        val sizes = HashMap<String, Long>()
        for (line in installed.lineSequence()) {
            val match = apkVersion.find(line) ?: continue
            local[match.groupValues[1]] = match.groupValues[2]
        }
        var current: String? = null
        for (line in metadata.lineSequence()) {
            if (line.isEmpty()) { current = null; continue }
            if (line.startsWith("P:")) { current = line.substring(2).takeIf { it in local }; continue }
            val name = current ?: continue
            when {
                line.startsWith("T:") -> descriptions[name] = line.substring(2).take(1000)
                line.startsWith("I:") -> line.substring(2).toLongOrNull()?.takeIf { it >= 0 }?.let { sizes[name] = it }
            }
        }
        for (line in available.lineSequence()) {
            val match = apkVersion.find(line) ?: continue
            val name = match.groupValues[1]
            remote[name] = match.groupValues[2]
            match.groups[3]?.let { descriptions[name] = it.value.take(1000) }
        }
        val upgradeNames = updates.lineSequence().mapNotNull { apkUpdate.find(it)?.groupValues?.get(1) }.toSet()
        val arch = architecture.trim()
        return (local.keys + remote.keys).map { name ->
            GuestPackage(name, local[name], remote[name], arch, "Configured apk repositories",
                name in upgradeNames, descriptions[name].orEmpty(), sizes[name])
        }
    }

    /** Debian control records have continuation lines; match exact architecture/version, never merge versions. */
    fun aptDetails(row: GuestPackage, text: String): GuestPackage {
        val records = Regex("\\r?\\n\\r?\\n").splitToSequence(text).map { record ->
            val fields = linkedMapOf<String, StringBuilder>()
            var key = ""
            record.lineSequence().forEach { line ->
                if ((line.startsWith(' ') || line.startsWith('\t')) && key.isNotEmpty()) {
                    val value = fields.getValue(key)
                    if (value.length < 12000) value.append('\n').append(line.trim().let { if (it == ".") "" else it }.take(12000 - value.length))
                }
                else if (": " in line) { key = line.substringBefore(": "); fields[key] = StringBuilder(line.substringAfter(": ").take(12000)) }
            }
            fields.mapValues { it.value.toString() }
        }
        val fields = records.firstOrNull { it["Package"] == row.name && it["Architecture"] == row.architecture && it["Version"] == (row.candidate ?: row.installed) } ?: return row
        return row.copy(description = (fields["Description-en"] ?: fields["Description"] ?: row.description).take(12000),
            candidateInstalledBytes = fields["Installed-Size"]?.toLongOrNull()?.takeIf { it in 0..Long.MAX_VALUE / 1024 }?.times(1024) ?: row.candidateInstalledBytes,
            downloadBytes = fields["Size"]?.toLongOrNull()?.takeIf { it >= 0 })
    }

}

/** Bounded structured capture. Call on IO; cancellation kills the owning PRoot and its traced children. */
object GuestCommand {
    data class Result(val exitCode: Int, val output: String)
    fun run(spec: ShellSpec, cancelled: () -> Unit, progress: (String) -> Unit = {}): Result {
        cancelled()
        val builder = ProcessBuilder(spec.arguments).directory(java.io.File(spec.cwd)).redirectErrorStream(true)
        builder.environment().clear(); builder.environment().putAll(spec.environment)
        val process = builder.start()
        val bytes = ByteArrayOutputStream()
        val readFailure = AtomicReference<Throwable?>()
        var reader: Thread? = null

        fun checkReader() {
            readFailure.get()?.let { throw IllegalStateException(it.message, it) }
        }

        try {
            process.outputStream.close()
            reader = thread(name = "guest-command-output", isDaemon = true) {
                try {
                    process.inputStream.use { input ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            check(n <= MAX_OUTPUT - bytes.size()) { "Package output exceeds 16 MiB; narrow the query" }
                            bytes.write(buffer, 0, n)
                            progress(String(buffer, 0, n, Charsets.UTF_8).takeLast(6000))
                        }
                    }
                } catch (error: Throwable) {
                    readFailure.set(error)
                }
            }
            val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(30)
            while (!process.waitFor(150, TimeUnit.MILLISECONDS)) {
                cancelled()
                checkReader()
                check(System.nanoTime() < deadline) { "Package operation timed out" }
            }
            reader.join(2000)
            check(!reader.isAlive) { "Package output did not close" }
            checkReader()
            cancelled()
            return Result(process.exitValue(), bytes.toString("UTF-8"))
        } finally {
            process.destroy()
            try {
                if (!process.waitFor(500, TimeUnit.MILLISECONDS)) process.destroyForcibly()
            } finally {
                process.inputStream.close()
                reader?.join(1000)
            }
        }
    }

    private const val MAX_OUTPUT = 16 * 1024 * 1024
}
