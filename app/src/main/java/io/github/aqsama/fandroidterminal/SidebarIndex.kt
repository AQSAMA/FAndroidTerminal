// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.linux.CliLauncher
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment

internal data class SidebarGroup(
    val name: String,
    val environment: LinuxEnvironment?,
    val sessions: List<SessionListEntry>,
    val launchers: List<CliLauncher>,
)

internal data class SidebarIndex(val sections: List<SidebarGroup>, val archived: List<SessionListEntry>)

/** Bucket once, then project visible groups in workspace order. Never re-label a missing guest as Android. */
internal fun sidebarIndex(
    sessions: List<SessionListEntry>,
    environments: List<LinuxEnvironment>,
    launchers: List<CliLauncher>,
    androidName: String,
    query: String,
): SidebarIndex {
    val filter = query.trim()
    val contexts = environments.associateBy { it.id }
    val entries = sessions.filterNot { it.archived }.groupBy { it.environmentId }
    val shortcuts = launchers.groupBy { it.environmentId }
    val archived = sessions.filter { entry ->
        if (!entry.archived) return@filter false
        val host = if (entry.environmentId == null) androidName else contexts[entry.environmentId]?.name.orEmpty()
        filter.isEmpty() || matchesTool(filter, "$host ${entry.title} ${entry.mode.identity}")
    }
    val sections = buildList {
        fun appendContext(environment: LinuxEnvironment?) {
            val id = environment?.id
            val name = environment?.name ?: androidName
            val entireGroup = filter.isEmpty() || matchesTool(filter, name)
            val candidates = entries[id].orEmpty()
            val links = if (id != null) shortcuts[id].orEmpty() else emptyList()
            val rows = if (entireGroup) candidates else candidates.filter {
                matchesTool(filter, "$name ${it.title} ${it.mode.identity}")
            }
            val actions = if (entireGroup) links else links.filter { matchesTool(filter, "$name ${it.name}") }
            if (entireGroup || rows.isNotEmpty() || actions.isNotEmpty()) {
                add(SidebarGroup(name, environment, rows, actions))
            }
        }
        appendContext(null)
        environments.forEach(::appendContext)
    }
    return SidebarIndex(sections, archived)
}
