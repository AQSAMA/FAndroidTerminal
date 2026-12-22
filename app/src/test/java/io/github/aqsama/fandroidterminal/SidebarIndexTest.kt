// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.ExecutionMode
import io.github.aqsama.fandroidterminal.runtime.linux.CliLauncher
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import io.github.aqsama.fandroidterminal.sessions.SessionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SidebarIndexTest {
    private val first = LinuxEnvironment("d1", "Debian Work", state = "Ready")
    private val second = LinuxEnvironment("d2", "Debian Test", state = "Ready")
    private val guests = listOf(first, second)
    private val roster = listOf(
        SessionListEntry("phone", "Console", null, false, SessionStatus.Running),
        SessionListEntry("one", "Terminal", first.id, false, SessionStatus.Running),
        SessionListEntry("two", "Terminal", second.id, false, SessionStatus.Running),
        SessionListEntry("past", "History", second.id, true, SessionStatus.Exited(0)),
    )
    private val launcher = CliLauncher("tool", "Monitor", first.id, "/root", listOf("top"))
    private fun index(q: String, entries: List<SessionListEntry> = roster) = sidebarIndex(
        entries, guests, "one", listOf("closed", "phone", "past", "two", "phone"), "Android", "Unavailable", q,
    )

    @Test fun currentAppearsOnceThenRecentAlternativesThenNewerUnrankedOnes() {
        val rows = index(" ")
        assertEquals(listOf("one", "phone", "two"), rows.open.map { it.session.id })
        assertEquals(listOf(first.name, "Android", second.name), rows.open.map { it.name })
        assertEquals(listOf("past"), rows.archived.map { it.session.id })
        val unranked = listOf(roster.first().copy(id = "old"), roster.first().copy(id = "new"))
        assertEquals(listOf("one", "phone", "two", "new", "old"),
            index("", roster + unranked).open.map { it.session.id })
    }

    @Test fun multiWordQueriesSpanContextAndSessionTitleAndIncludeArchivedMatches() {
        assertEquals("one", index("terminal  WORK").open.single().session.id)
        assertEquals("past", index("test history").archived.single().session.id)
        assertTrue(index("history").open.isEmpty())
        assertTrue(index("Android").archived.isEmpty())
        assertTrue(index("Monitor").open.isEmpty())
    }

    @Test fun missingGuestIsStillManageableAndNeverMislabelledAndroid() {
        val lost = roster[1].copy(environmentId = "gone")
        val entry = index("", listOf(lost)).open.single()
        assertEquals("Unavailable", entry.name)
        assertNull(entry.guest)
        assertEquals("", entry.distribution)
        assertTrue(index("Android", listOf(lost, lost.copy(archived = true, id = "other"))).archived.isEmpty())
        assertTrue(index("Android", listOf(lost)).open.isEmpty())
    }

    @Test fun searchMatchesActualProviderIdentityNotJustGenericAndroidMode() {
        val provider = roster.first().copy(mode = ExecutionMode.Shizuku, executionIdentity = "Android · Shizuku · UID 2000")
        assertEquals(provider, index("2000 shizuku", listOf(provider)).open.single().session)
        assertTrue(index("UID 3000", listOf(provider)).open.isEmpty())
    }

    @Test fun launchersStayBoundToGuestIdentityAndDoNotAppearAsSessions() {
        val tools = listOf(launcher, launcher.copy(id = "stale", environmentId = "gone"))
        val matches = directoryShortcuts(guests, tools, emptySet(), "Monitor work")
        assertEquals(first, matches.single().guest)
        assertEquals(listOf(launcher), matches.single().tools)
        assertTrue(directoryShortcuts(guests, tools, emptySet(), "test monitor").isEmpty())
        val busy = directoryShortcuts(guests, tools, setOf(second.id), "test")
        assertEquals(second, busy.single().guest)
        assertTrue(busy.single().tools.isEmpty())
    }

    @Test fun regularLaunchRespectsReadinessAndEvenArchivedChrootOwners() {
        val active = roster + roster.last().copy(mode = ExecutionMode.Chroot, id = "blocked", status = SessionStatus.Running)
        assertTrue(canStartRegular(first, active, setOf(second.id)))
        assertFalse(canStartRegular(second, active, emptySet()))
        assertFalse(canStartRegular(first, active, setOf(first.id)))
        assertFalse(canStartRegular(first, active, setOf("workspace-backup")))
        assertFalse(canStartRegular(first.copy(state = "Installing"), roster, emptySet()))
    }
}
