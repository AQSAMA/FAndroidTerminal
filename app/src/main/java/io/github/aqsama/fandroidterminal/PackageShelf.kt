// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.aqsama.fandroidterminal.runtime.linux.GuestPackage
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import io.github.aqsama.fandroidterminal.runtime.linux.PackageMetadata
import io.github.aqsama.fandroidterminal.sessions.EnvironmentManager.PackageSnapshot

/** Keep only the identity and action-bearing state, not the catalog or a simulation. */
internal class PackageCheck(guest: LinuxEnvironment, row: GuestPackage) {
    private val distribution = guest.distribution
    private val release = guest.release
    val architecture = row.architecture
    private val installed = row.installed != null
    private val upgradable = row.updateAvailable

    // A refresh may offer a new version, but must not turn an install into a removal.
    fun matches(guest: LinuxEnvironment, row: GuestPackage): Boolean =
        guest.distribution == distribution && guest.release == release && row.architecture == architecture &&
            (row.installed != null) == installed && row.updateAvailable == upgradable
}

/** No permission to apply is retained. Names and guests come from the original review, never the logs. */
internal class PackageReviewSource(
    val plan: PackagePlan, val selection: Map<String, PackageCheck>,
    val guests: Map<String, LinuxEnvironment>, val checks: Map<String, PackageCheck>,
) {
    fun matches(current: Map<String, LinuxEnvironment>, selected: Map<String, PackageCheck>): Boolean =
        selected === selection && plan.groups.keys == guests.keys && guests.all { (id, guest) -> current[id] == guest }
}

internal class PackageRecovery(
    val scope: String?, val source: PackageReviewSource, private val beforeRead: Map<String, Long?>,
) {
    fun needsRead(id: String, snapshot: PackageSnapshot?, stale: Boolean): Boolean =
        (id in beforeRead && (snapshot == null || snapshot.readAt == beforeRead[id])) ||
            (stale && (id in beforeRead || source.checks.keys.any { it.substringBefore('|') == id }))

    fun rowsStillMatch(guests: Map<String, LinuxEnvironment>, snapshots: Map<String, PackageSnapshot>): Boolean {
        val checks = source.checks
        if (checks.isEmpty()) return true
        val rows = selectedRows(checks.keys, checks) { snapshots[it]?.packages.orEmpty() }
        return checks.all { (key, check) ->
            val guest = guests[key.substringBefore('|')] ?: return@all false
            val row = rows[key] ?: return@all false
            check.matches(guest, row) && guest.packageKey(row) == key
        }
    }
}

/**
 * Workspace memory only. The combined route (null) never borrows a guest's checks or
 * vice versa. Searches and filters change visibility, not the scope of a selection.
 */
internal class PackageShelf(private var generation: String? = null) {
    private val scopes = mutableStateMapOf<String?, Map<String, PackageCheck>>()
    private val inUseAt = mutableStateMapOf<String, Long>()
    private var pendingRecovery by mutableStateOf<PackageRecovery?>(null)

    fun recovery(owner: String, scope: String?): PackageRecovery? =
        pendingRecovery?.takeIf { owner == generation && it.scope == scope &&
            it.source.selection === selection(owner, scope) }

    fun rememberRecovery(
        owner: String, scope: String?, source: PackageReviewSource, current: Map<String, LinuxEnvironment>,
        blocked: Set<String>, snapshots: Map<String, PackageSnapshot>,
    ): Boolean {
        if (owner != generation || blocked.isEmpty() || !source.plan.groups.keys.containsAll(blocked) ||
            !source.matches(current, selection(owner, scope))) return false
        pendingRecovery = PackageRecovery(scope, source, blocked.associateWith { snapshots[it]?.readAt })
        return true
    }

    fun clearRecovery(owner: String, recovery: PackageRecovery) {
        if (owner == generation && pendingRecovery === recovery) pendingRecovery = null
    }

    fun bind(owner: String?) {
        if (generation == owner) return
        scopes.clear()
        inUseAt.clear()
        pendingRecovery = null
        generation = owner
    }

    /** Only an authoritative, loaded roster may expire a guest's shelf. Combined
     * selections keep missing entries visible for explicit removal, never a silent subset. */
    fun observe(owner: String, ready: Set<String>, occupied: Set<String>, snapshots: Map<String, PackageSnapshot>) {
        if (owner != generation) return
        scopes.keys.filterNotNull().filterNot { it in ready }.forEach { scopes.remove(it) }
        pendingRecovery?.let { recovery ->
            if (!ready.containsAll(recovery.source.guests.keys) ||
                recovery.source.selection !== selection(owner, recovery.scope)) pendingRecovery = null
        }
        inUseAt.keys.filterNot { it in ready && snapshots[it]?.readAt == inUseAt[it] }.forEach { inUseAt.remove(it) }
        for (id in occupied) {
            if (id in ready) snapshots[id]?.let { if (inUseAt[id] != it.readAt) inUseAt[id] = it.readAt }
        }
    }

    // Loading details replaces a snapshot but does not reread its installed state.
    fun needsRead(owner: String, id: String, snapshot: PackageSnapshot?): Boolean =
        owner != generation || snapshot == null || inUseAt[id] == snapshot.readAt

    fun selection(owner: String, target: String?): Map<String, PackageCheck> =
        if (owner == generation) scopes[target].orEmpty() else emptyMap()

    /** A late click may not use the next catalog or the next selection's review. */
    fun canReview(
        owner: String, target: String?, checks: Map<String, PackageCheck>, plan: PackagePlan,
        shown: Map<String, PackageSnapshot>, latest: Map<String, PackageSnapshot>,
    ): Boolean = checks.isNotEmpty() && selection(owner, target) === checks &&
        plan.groups.all { (id, names) ->
            names.isNotEmpty() && names.all { "$id|$it" in checks } &&
                shown[id] === latest[id] && !needsRead(owner, id, latest[id])
        }

    fun add(owner: String, target: String?, guest: LinuxEnvironment, row: GuestPackage): Boolean {
        if (owner != generation || !guest.ready || target != null && target != guest.id) return false
        val key = guest.packageKey(row)
        val checks = scopes[target].orEmpty()
        if (key in checks) return true
        if (checks.size >= MAX_PACKAGE_SELECTION || checks.isEmpty() && scopes.size >= MAX_SCOPES) return false
        // Bound even guest-supplied fields and reject anything the manager would split or reject.
        val name = key.substringAfter('|')
        if (name.length !in 1..180 || row.architecture.length !in 1..180) return false
        try {
            if (PackageMetadata.names(name) != listOf(name)) return false
        } catch (_: IllegalArgumentException) { return false }
        if (pendingRecovery?.scope == target) pendingRecovery = null
        scopes[target] = checks + (key to PackageCheck(guest, row))
        return true
    }

    fun remove(owner: String, target: String?, key: String) {
        val checks = selection(owner, target)
        if (key !in checks) return
        if (pendingRecovery?.scope == target) pendingRecovery = null
        if (checks.size == 1) scopes.remove(target) else scopes[target] = checks - key
    }

    fun clear(owner: String, target: String?) {
        if (owner == generation) {
            if (pendingRecovery?.scope == target) pendingRecovery = null
            scopes.remove(target)
        }
    }

    private companion object {
        // EnvironmentManager admits up to 20 installed guests, plus one combined view.
        const val MAX_SCOPES = 21
    }
}
