// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.ExecutionMode
import io.github.aqsama.fandroidterminal.runtime.linux.CliLauncher
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment

internal data class DirectoryEntry(
    val session: SessionListEntry,
    val name: String,
    val guest: LinuxEnvironment?,
) {
    // A guest still loading (or no longer registered) is not an Android shell.
    val distribution: String? get() = if (session.environmentId == null) null else guest?.distribution.orEmpty()
}

internal data class SidebarIndex(val open: List<DirectoryEntry>, val archived: List<DirectoryEntry>)

/** The roster owns membership. Recency only ranks it: current, recently visited, then newest. */
internal fun orderedSessions(
    sessions: List<SessionListEntry>, selectedId: String?, recent: List<String>,
): List<SessionListEntry> {
    val rank = recent.distinct().withIndex().associate { it.value to it.index }
    return sessions.asReversed().sortedBy { if (it.id == selectedId) -1 else rank[it.id] ?: Int.MAX_VALUE }
}

internal fun sidebarIndex(
    sessions: List<SessionListEntry>, environments: List<LinuxEnvironment>, selectedId: String?,
    recent: List<String>, androidName: String, missingGuest: String, query: String,
): SidebarIndex {
    val guests = environments.associateBy { it.id }
    val (archived, open) = orderedSessions(sessions, selectedId, recent).mapNotNull { session ->
        val guest = guests[session.environmentId]
        val name = if (session.environmentId == null) androidName else guest?.name ?: missingGuest
        if (query.isNotBlank()) {
            val searchable = "$name ${guest?.distribution.orEmpty()} ${session.title} ${session.executionIdentity}"
            if (!matchesTool(query, searchable)) return@mapNotNull null
        }
        DirectoryEntry(session, name, guest)
    }.partition { it.session.archived }
    return SidebarIndex(open, archived)
}

internal data class DirectoryShortcuts(val guest: LinuxEnvironment, val tools: List<CliLauncher>)

/** Never resolve a saved command by a display name, even if the original instance was deleted. */
internal fun directoryShortcuts(
    environments: List<LinuxEnvironment>, launchers: List<CliLauncher>, busy: Set<String>, query: String,
): List<DirectoryShortcuts> {
    val byGuest = launchers.groupBy { it.environmentId }
    return environments.mapNotNull { guest ->
        val context = guest.name + " " + guest.distribution
        val matches = byGuest[guest.id].orEmpty().filter { matchesTool(query, context + " " + it.name) }
        val attention = (guest.id in busy || !guest.ready) && matchesTool(query, context)
        if (matches.isEmpty() && !attention) null else DirectoryShortcuts(guest, matches)
    }
}

/** Presentation guard only. SessionAdmission still checks locks and the actual roster at launch. */
internal fun canStartRegular(
    guest: LinuxEnvironment, sessions: List<SessionListEntry>, busy: Set<String>,
): Boolean = guest.ready && guest.id !in busy && "workspace-backup" !in busy &&
    sessions.none { it.environmentId == guest.id && it.mode == ExecutionMode.Chroot }
