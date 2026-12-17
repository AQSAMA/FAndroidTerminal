// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.linux.GuestPackage
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import io.github.aqsama.fandroidterminal.runtime.linux.PackageMetadata

internal const val MAX_PACKAGE_SELECTION = 100

internal enum class PackageCatalogAction { Read, Refresh, ReviewSessions, ReviewAll, Repair, Import, Profile }

/** Only the service knows the command line. These are the paired simulation/apply contracts. */
internal enum class PackageIntent(val preview: String, val apply: String) {
    Install("Review", "Install"),
    Update("Review upgrades", "Upgrade"),
    Remove("Review removal", "Remove"),
    UpdateAll("Review upgrades", "Upgrade"),
}

internal fun LinuxEnvironment.packageKey(row: GuestPackage): String {
    val arch = if (distribution == "alpine" || row.architecture == "all") "" else ":${row.architecture}"
    return "$id|${row.name}$arch"
}

/**
 * An empty name list means *all* updates to the guest manager. Never build that
 * list by filtering a selection, even if no package is eligible for an update.
 */
internal class PackagePlan private constructor(
    val intent: PackageIntent,
    val groups: Map<String, List<String>>,
    val omitted: Int = 0,
) {
    val count = groups.values.sumOf { it.size }

    /** Return controls cannot reuse a preview identity or its old click handlers. */
    fun freshReview(): PackagePlan = PackagePlan(intent, groups, omitted)

    fun available(guests: Map<String, LinuxEnvironment>, occupied: Set<String>, busy: Boolean): Boolean =
        !busy && groups.all { (id, _) ->
            val guest = guests[id]
            guest != null && guest.ready && id !in occupied &&
                !(guest.distribution == "alpine" && intent == PackageIntent.Update)
        }

    /** A prior simulation can survive a failed batch admission. Check this batch's results too. */
    fun canApply(
        guests: Map<String, LinuxEnvironment>, occupied: Set<String>, busy: Boolean,
        reviews: Map<String, List<String>>, outcomes: Map<String, String>,
    ): Boolean = available(guests, occupied, busy) && groups.keys == outcomes.keys &&
        groups.all { (id, names) -> outcomes[id] == "Complete" && reviews[id] == names }

    companion object {
        fun allUpdates(ids: Set<String>): PackagePlan {
            require(ids.isNotEmpty())
            return PackagePlan(PackageIntent.UpdateAll, ids.associateWith { emptyList() })
        }

        /** Pasted names are deliberate requests, not conclusions drawn from missing catalog rows. */
        fun imported(guest: LinuxEnvironment, text: String): PackagePlan {
            val names = PackageMetadata.importNames(text)
            require(names.isNotEmpty())
            require(guest.distribution != "alpine" || names.none { ':' in it })
            return PackagePlan(PackageIntent.Install, mapOf(guest.id to names))
        }

        /** Produce explicitly counted subsets. Never resolve a stale selection to another target. */
        fun options(
            selection: List<String>, resolved: Map<String, GuestPackage>, guests: Map<String, LinuxEnvironment>,
        ): List<PackagePlan> {
            if (selection.size !in 1..MAX_PACKAGE_SELECTION || selection.toSet().size != selection.size) return emptyList()
            val install = mutableListOf<String>()
            val update = mutableListOf<String>()
            val remove = mutableListOf<String>()
            for (key in selection) {
                val guest = guests[key.substringBefore('|')] ?: return emptyList()
                val row = resolved[key] ?: return emptyList()
                if (!guest.ready || guest.packageKey(row) != key) return emptyList()
                if (row.installed == null) {
                    install += key
                } else {
                    remove += key
                    if (row.updateAvailable && guest.distribution != "alpine") update += key
                }
            }
            fun plan(intent: PackageIntent, keys: List<String>): PackagePlan? {
                if (keys.isEmpty()) return null
                val groups = keys.groupBy({ it.substringBefore('|') }, { it.substringAfter('|') })
                return PackagePlan(intent, groups, selection.size - keys.size)
            }
            return listOfNotNull(plan(PackageIntent.Install, install), plan(PackageIntent.Update, update),
                plan(PackageIntent.Remove, remove))
        }
    }
}

private val managerExit = Regex("""^Package (?:command|manager) exited (-?[0-9]{1,10})(?:[.]|$)""")

internal fun packageExitCode(outcome: String?): String? =
    outcome?.let { managerExit.find(it)?.groupValues?.get(1) }

/** Diagnostic wording only. Never extract a package name or target from output,
 * and never use a guessed cause to enable or dispatch an operation. */
internal fun packageMissingDiagnostic(outcome: String?, output: String?): Boolean =
    missingPackageNames(outcome, output).any()

/** Return a validated name from the reviewed request, never a token from guest output.
 * An ambiguous or unmatched diagnostic is not enough to name a package. */
internal fun requestedMissingPackage(outcome: String?, output: String?, requested: List<String>): String? {
    val diagnostics = missingPackageNames(outcome, output).distinct().take(2).toList()
    val missing = diagnostics.singleOrNull() ?: return null
    return requested.singleOrNull { name ->
        name == missing && runCatching { PackageMetadata.names(name) == listOf(name) }.getOrDefault(false)
    }
}

private fun missingPackageNames(outcome: String?, output: String?): Sequence<String> {
    if (packageExitCode(outcome) == null || output.isNullOrBlank()) return emptySequence()
    val lines = output.lineSequence().map { it.trimStart() }
    val apk = lines.any { it == "ERROR: unable to select packages:" }
    return lines.mapNotNull { line ->
        when {
            line.startsWith("E: Unable to locate package ") -> line.removePrefix("E: Unable to locate package ")
            line.startsWith("E: Package '") && line.endsWith("' has no installation candidate") ->
                line.removePrefix("E: Package '").removeSuffix("' has no installation candidate")
            apk && line.endsWith(" (no such package):") -> line.removeSuffix(" (no such package):")
            else -> null
        }
    }
}

/** A return shortcut is only relevant to a completed Git install in the initiating guest. */
internal fun PackagePlan.installsGitFor(id: String?): Boolean =
    id != null && intent == PackageIntent.Install && groups.keys == setOf(id) &&
        groups.getValue(id).any { it.substringBefore(':') == "git" }

/** Counts the same lazy items rendered beneath each catalog header. */
internal class PackageCatalogRows(val hasSnapshot: Boolean, matchCount: Int?, limit: Int) {
    val visibleCount = if (hasSnapshot) minOf(matchCount ?: 0, limit) else 0
    val hasMore = hasSnapshot && (matchCount ?: 0) > visibleCount
    val itemCount = when {
        !hasSnapshot -> 0
        visibleCount == 0 -> 1 // loading or empty
        hasMore -> visibleCount + 1
        else -> visibleCount
    }
}

internal fun packageCatalogHeaderIndex(
    sections: Map<String, PackageCatalogRows>, id: String, showScopeRow: Boolean,
): Int? {
    var index = if (showScopeRow) 1 else 0
    for ((guestId, rows) in sections) {
        if (guestId == id) return index
        index += 1 + rows.itemCount
    }
    return null
}
