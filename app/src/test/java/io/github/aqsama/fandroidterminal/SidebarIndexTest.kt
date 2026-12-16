// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.linux.CliLauncher
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import io.github.aqsama.fandroidterminal.sessions.SessionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SidebarIndexTest {
    private val first = LinuxEnvironment("d1", "Debian Work")
    private val second = LinuxEnvironment("d2", "Debian Test")
    private val roster = listOf(
        SessionListEntry("phone", "Console", null, false, SessionStatus.Running),
        SessionListEntry("one", "Terminal", first.id, false, SessionStatus.Running),
        SessionListEntry("two", "Terminal", second.id, false, SessionStatus.Running),
        SessionListEntry("past", "History", second.id, true, SessionStatus.Exited(0)),
    )
    private val launcher = CliLauncher("tool", "Monitor", first.id, "/root", listOf("top"))
    private fun index(q: String) = sidebarIndex(roster, listOf(first, second), listOf(launcher), "Android", q)

    @Test fun groupingKeepsIdenticallyNamedSessionsAndToolsInTheirOwnWorkspace() {
        val all = index("  ")
        assertEquals(listOf("Android", first.name, second.name), all.sections.map { it.name })
        assertEquals(listOf("phone", "one", "two"), all.sections.flatMap { it.sessions }.map { it.id })
        assertEquals(listOf(launcher), all.sections[1].launchers)
        assertTrue(all.sections.last().launchers.isEmpty())
        assertEquals(listOf("past"), all.archived.map { it.id })
    }

    @Test fun multiWordQueriesCanSpanContextAndSessionTitleWithoutExposingUnrelatedShortcuts() {
        val scoped = index("terminal  WORK")
        assertEquals("one", scoped.sections.single().sessions.single().id)
        assertTrue(scoped.sections.single().launchers.isEmpty())
        assertEquals(launcher, index("Monitor work").sections.single().launchers.single())
        assertEquals("past", index("test history").archived.single().id)
        assertTrue(index("history").sections.isEmpty())
        assertTrue(index("Android").archived.isEmpty())
    }

    @Test fun quickSwitchRanksRecentAlternativesButSearchIncludesTheCurrentTab() {
        val recent = listOf("closed", "phone", "past", "two")
        assertEquals(listOf("phone", "two"), orderedSessions(roster, "one", recent, true).map { it.id })
        assertEquals(listOf("phone", "one", "two"), orderedSessions(roster, "one", recent, false).map { it.id })
    }
}
