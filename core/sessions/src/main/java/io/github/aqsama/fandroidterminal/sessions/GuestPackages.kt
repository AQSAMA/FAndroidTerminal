// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import io.github.aqsama.fandroidterminal.runtime.linux.*
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** A simulation and its matching write are built from the same distribution-specific plan. */
internal enum class PackageChange(val review: String, val apply: String) {
    Install("Review", "Install"),
    Remove("Review removal", "Remove"),
    Upgrade("Review upgrades", "Upgrade");

    fun arguments(alpine: Boolean, simulate: Boolean, names: List<String>): List<String> {
        require(this == Upgrade || names.isNotEmpty())
        val operation = when (this) {
            Install -> if (alpine) "add" else "install"
            Remove -> if (alpine) "del" else "remove"
            Upgrade -> if (alpine || names.isEmpty()) "upgrade" else "install"
        }
        return buildList {
            if (alpine) {
                add("apk")
                add(operation)
                if (simulate) add("--simulate")
            } else {
                if (simulate) addAll(listOf("apt-get", "--simulate"))
                else addAll(nonInteractive + listOf("apt-get", "-y"))
                // APT reads a trailing "-" as a removal even after "--". Apply the
                // same prohibition to preview, package profiles and actual writes.
                if (this@PackageChange != Remove) add("--no-remove")
                add(operation)
                if (names.isNotEmpty()) {
                    if (this@PackageChange == Upgrade) add("--only-upgrade")
                    add("--")
                }
            }
            addAll(names)
        }
    }

    companion object {
        fun forAction(action: String) = entries.firstOrNull { action == it.review || action == it.apply }
    }
}

private val nonInteractive = listOf("/usr/bin/env", "DEBIAN_FRONTEND=noninteractive")

private fun updateIndex(alpine: Boolean) = if (alpine) listOf("apk", "update")
    else listOf("apt-get", "update", "-o", "APT::Update::Error-Mode=any")

/** Bounded live output. A reader thread cannot publish more text once its command has ended. */
internal class PackageTail(
    private val clock: () -> Long = System::nanoTime,
    private val publish: (String) -> Unit,
) {
    private val text = StringBuilder()
    private var sent: Long? = null
    private var finished = false

    @Synchronized
    fun append(chunk: String) {
        if (finished) return
        val start = (chunk.length - LIMIT).coerceAtLeast(0)
        val overflow = text.length + (chunk.length - start) - LIMIT
        if (overflow > 0) text.delete(0, overflow)
        text.append(chunk, start, chunk.length)
        val now = clock()
        val last = sent
        if (last == null || now - last >= 80_000_000L) {
            publish(text.toString())
            sent = now
        }
    }

    @Synchronized
    fun finish(complete: String? = null) {
        if (finished) return
        finished = true
        // A complete capture also repairs UTF-8 characters split between live reads.
        if (complete != null) publish(complete.takeLast(LIMIT))
        else if (text.isNotEmpty()) publish(text.toString())
    }

    private companion object { const val LIMIT = 12_000 }
}

/** Package state belongs to environment identities, not to the currently displayed screen. */
internal class GuestPackages(
    private val files: EnvironmentFiles,
    private val nativeDir: () -> File,
) {
    private val catalogs = MutableStateFlow<Map<String, EnvironmentManager.PackageSnapshot>>(emptyMap())
    val packages = catalogs.asStateFlow()
    private val logs = MutableStateFlow<Map<String, String>>(emptyMap())
    val output = logs.asStateFlow()
    val results = MutableStateFlow<Map<String, EnvironmentManager.PackageResult>>(emptyMap())
    private val reviewed = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    val reviews = reviewed.asStateFlow()
    private val changes = mutableMapOf<String, PackageChange>()

    /** Check before admission. A busy service or denied foreground start consumes no review. */
    fun verify(id: String, action: String, selected: List<String>) {
        val change = PackageChange.forAction(action)
        if (change == null) {
            require(action in listOf("Read", "Refresh", "Repair", "Details"))
            if (action == "Details") require(selected.size == 1)
            return
        }
        require(change == PackageChange.Upgrade || selected.isNotEmpty())
        if (action == change.apply) {
            check(changes[id] == change && reviewed.value[id] == selected) { "Review this operation first" }
        }
    }

    fun invalidate(id: String, dropCatalog: Boolean = false) {
        changes.remove(id)
        reviewed.update { it - id }
        logs.update { it - id }
        results.update { it - id }
        if (dropCatalog) catalogs.update { it - id }
    }

    fun completed(id: String, action: String, selected: List<String>, failure: Exception?) {
        val change = PackageChange.forAction(action)
        if (failure == null && change != null && action == change.review) {
            changes[id] = change
            reviewed.update { it + (id to selected) }
        }
        val outcome = operationOutcome(failure)
        val writing = action == change?.apply || action == "Repair"
        val interruptedWrite = failure is java.util.concurrent.CancellationException && writing
        // A failed manager command may have made partial changes. Keep the
        // outcome and logs, not stale package rows that could enable replay.
        if (failure != null && (writing || action == "Refresh")) catalogs.update { it - id }
        results.update { it + (id to EnvironmentManager.PackageResult(outcome, interruptedWrite)) }
    }

    /** One runner per operation; commands share the checked instance but never Android's environment. */
    inner class Worker(environment: LinuxEnvironment, private val cancel: () -> Unit) {
        private val id = environment.id
        private val guest = environment.copy(startDirectory = "/root")
        private val alpine = guest.distribution == "alpine"
        private val root = files.root(id)
        private val temporary = File(files.instance(id), "runtime-tmp")

        private fun run(argv: List<String>, visible: Boolean = true): String {
            cancel()
            val spec = LinuxLaunch.specification(nativeDir(), root, temporary, guest, argv)
            val tail = if (!visible) null else PackageTail { text -> logs.update { it + (id to text) } }
            var complete: String? = null
            val result = try {
                GuestCommand.run(spec, cancel) { tail?.append(it) }.also { complete = it.output }
            } finally {
                tail?.finish(complete)
            }
            check(result.exitCode == 0) {
                "Package command exited ${result.exitCode}. Review package output. Locks are never removed; wait for other managers, then retry. Interrupted dpkg operations may need Repair."
            }
            return result.output
        }

        fun provision(names: List<String>) {
            run(updateIndex(alpine))
            run(PackageChange.Install.arguments(alpine, false, names))
        }

        fun installTool(prerequisites: List<String>, installer: () -> String) {
            run(PackageChange.Install.arguments(false, false, prerequisites))
            cancel()
            run(listOf("/bin/sh", "-c", installer(), "fandroid-tools", "opencode"))
        }

        fun perform(action: String, selected: List<String>, report: (String) -> Unit) {
            val change = PackageChange.forAction(action)
            when {
                change != null -> {
                    val simulate = action == change.review
                    run(change.arguments(alpine, simulate, selected))
                    if (simulate) return
                }
                action == "Details" -> return details(selected.single())
                action == "Refresh" -> run(updateIndex(alpine))
                action == "Repair" -> run(if (alpine) listOf("apk", "fix") else nonInteractive + listOf("dpkg", "--configure", "-a"))
                else -> require(action == "Read")
            }
            report("Reading package metadata…")
            val rows = if (alpine) PackageMetadata.apk(
                run(listOf("apk", "search", "-v"), false),
                run(listOf("apk", "info", "-v"), false),
                run(listOf("apk", "--print-arch"), false),
                run(listOf("apk", "version", "-l", "<"), false),
                run(listOf("cat", "/lib/apk/db/installed"), false),
            ) else PackageMetadata.apt(
                run(listOf("apt", "list"), false),
                run(listOf("apt", "list", "--installed"), false),
                run(listOf("apt-cache", "search", "."), false),
                run(listOf("dpkg-query", "-W", "-f=\${Package}\t\${Architecture}\t\${Installed-Size}\n"), false),
            )
            cancel()
            val now = System.currentTimeMillis()
            val refreshed = if (action == "Refresh") now else catalogs.value[id]?.refreshedAt
            catalogs.update { it + (id to EnvironmentManager.PackageSnapshot(rows, now, refreshed)) }
        }

        private fun details(selection: String) {
            val old = catalogs.value[id] ?: error("Read packages first")
            if (alpine) return
            val name = selection.substringBefore(':')
            val arch = selection.substringAfter(':', "")
            val description = run(listOf("apt-cache", "show", "--no-all-versions", selection), false)
            val updated = old.packages.mapIndexed { index, row ->
                if (index % 1024 == 0) cancel()
                if (row.name == name && (arch.isEmpty() || row.architecture == arch)) {
                    PackageMetadata.aptDetails(row, description)
                } else row
            }
            cancel()
            catalogs.update { it + (id to old.copy(packages = updated)) }
        }
    }
}
