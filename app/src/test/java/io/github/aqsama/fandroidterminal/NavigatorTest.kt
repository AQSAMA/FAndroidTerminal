// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigatorTest {
    private fun Navigator.expect(details: List<Screen> = emptyList()) {
        assertEquals(listOf(Screen.Runbook) + details, stack)
        assertEquals(details.lastOrNull() ?: Screen.Runbook, current)
        assertEquals(details.isNotEmpty(), canGoBack)
    }

    private fun Navigator.recreate() = Navigator.restoreRoutes(savedRoutes())

    @Test fun backAfterRecreationRetracesEachJourneyAndStopsAtRunbook() {
        val journeys = listOf(
            listOf(Screen.Terminal, Screen.Settings, Screen.Appearance, Screen.Packages("d1", "fish shell")),
            listOf(Screen.Device, Screen.Environments, Screen.Unkernel),
            listOf(Screen.Files("work"), Screen.Files("home"), Screen.Packages(null, "محرر نصوص")),
        )
        for (journey in journeys) {
            val original = Navigator(emptyList())
            journey.forEach(original::push)
            val resumed = original.recreate()
            for (depth in journey.size downTo 0) {
                resumed.expect(journey.take(depth))
                assertEquals("Back at depth $depth", depth > 0, resumed.pop())
            }
            resumed.expect()
            original.expect(journey)
        }
    }

    @Test fun upgradesReplaceOnlyTheOldImplicitRootAndNewSavesPreserveAChosenTerminal() {
        Navigator.restoreRoutes(listOf("Terminal")).expect()
        Navigator.restoreRoutes(listOf("Terminal", "Settings", "Appearance"))
            .expect(listOf(Screen.Settings, Screen.Appearance))
        val nav = Navigator(listOf(Screen.Runbook, Screen.Environments, Screen.Terminal))
        assertEquals(listOf("Runbook", "Terminal"), nav.savedRoutes())
        val restored = nav.recreate()
        restored.expect(listOf(Screen.Terminal))
        assertTrue(restored.pop())
        restored.expect()
    }

    @Test fun reopeningOrReplacingWithAnAncestorUnwindsInsteadOfDuplicatingIt() {
        val path = listOf(Screen.Settings, Screen.Keyboard)
        for (replace in listOf(false, true)) {
            val nav = if (replace) Navigator(path) else Navigator(emptyList()).apply { path.forEach(::push) }
            nav.expect(path)
            fun go(screen: Screen) {
                if (replace) nav.replace(screen) else nav.push(screen)
            }
            go(Screen.Keyboard)
            nav.expect(path)
            go(Screen.Settings)
            nav.expect(listOf(Screen.Settings))
            repeat(2) {
                go(Screen.Terminal)
                nav.expect(listOf(Screen.Terminal))
                go(Screen.Runbook)
                nav.expect()
                assertFalse(nav.pop())
            }
            go(Screen.Keyboard)
            assertTrue(nav.pop())
            nav.expect()
        }
    }

    @Test fun replacingADetailLeavesItsParentAndHomeClearsEvenARestoredPath() {
        val nav = Navigator(listOf(Screen.Device, Screen.Environments, Screen.Unkernel)).recreate()
        assertTrue(nav.pop())
        nav.expect(listOf(Screen.Device, Screen.Environments))
        nav.replace(Screen.Backup)
        nav.expect(listOf(Screen.Device, Screen.Backup))
        assertTrue(nav.pop())
        nav.expect(listOf(Screen.Device))
        nav.home()
        nav.expect(listOf(Screen.Terminal))
        nav.recreate().expect(listOf(Screen.Terminal))
        assertTrue(nav.pop())
        nav.expect()
        nav.recreate().expect()
    }

    @Test fun overflowEvictsOnlyTheOldestDetailsAcrossAllEntryPoints() {
        val visits = List(30) { Screen.Files("e$it") }
        val nav = Navigator(emptyList())
        visits.forEachIndexed { index, screen ->
            nav.push(screen)
            val retained = visits.take(index + 1).takeLast(15)
            nav.expect(retained)
            nav.recreate().expect(retained)
        }
        Navigator(visits).expect(visits.takeLast(15))
        Navigator.restoreRoutes(visits.map { it.encode() }).expect(visits.takeLast(15))
    }

    @Test fun routeNamesAndSeparatorsRemainCompatibleWithSavedState() {
        // Do not derive expected wire names from the Kotlin classes: release builds can rename them.
        val records = mapOf(
            "Runbook" to Screen.Runbook,
            "Terminal" to Screen.Terminal,
            "Device" to Screen.Device,
            "Unkernel" to Screen.Unkernel,
            "Environments" to Screen.Environments,
            "Launchers" to Screen.Launchers,
            "Backup" to Screen.Backup,
            "Settings" to Screen.Settings,
            "Appearance" to Screen.Appearance,
            "Keyboard" to Screen.Keyboard,
            "TerminalBehavior" to Screen.TerminalBehavior,
            "Access" to Screen.Access,
            "GuestDefaults" to Screen.GuestDefaults,
            "About" to Screen.About,
            "Environment\u0000e1" to Screen.Environment("e1"),
            "Files\u0000work" to Screen.Files("work"),
            "Packages\u0000\u0000" to Screen.Packages(),
            "Packages\u0000d1\u0000fish shell" to Screen.Packages("d1", "fish shell"),
        )
        for ((record, screen) in records) {
            assertEquals(record, screen.encode())
            assertEquals(screen, Screen.decode(record))
        }
    }

    @Test fun invalidRecordsAreNotHomeActionsAndLegacyPackagesKeepTheirGuest() {
        val damaged = listOf(
            "Environment", "Files\u0000", "FutureScreen", "Environment\u0000id\u0000garbage",
            "Terminal\u0000", "Runbook\u0000", "Packages", "Device\u0000ignored", "Files\u0000bad\nid",
        )
        for (record in damaged) {
            assertNull(record, Screen.decodeOrNull(record))
            assertEquals(record, Screen.Runbook, Screen.decode(record))
        }
        val nav = Navigator.restoreRoutes(listOf("Settings") + damaged + listOf("Packages\u0000e1", "About"))
        nav.expect(listOf(Screen.Settings, Screen.Packages("e1"), Screen.About))
        assertTrue(nav.pop())
        nav.expect(listOf(Screen.Settings, Screen.Packages("e1")))
        nav.recreate().expect(listOf(Screen.Settings, Screen.Packages("e1")))
    }

    @Test fun persistenceHonorsIdAndRecordLimitsWithoutTruncatingOrSplittingBadQueries() {
        val id = "g".repeat(96)
        val query = "x".repeat(1024 - "Packages\u0000guest\u0000".length)
        val valid = listOf(Screen.Environment(id), Screen.Files(id), Screen.Packages("guest", query))
        val invalid = listOf(
            Screen.Environment(id + "g"), Screen.Files(id + "g"), Screen.Packages(id + "g"),
            Screen.Packages("guest", query + "x"), Screen.Packages("guest", "x".repeat(2000)),
            Screen.Packages("guest", "has\u0000separator"), Screen.Packages("guest", "line\nbreak"),
        )
        val nav = Navigator(valid + invalid + Screen.Files("valid"))
        assertEquals(listOf("Runbook") + valid.map { it.encode() } + "Files\u0000valid", nav.savedRoutes())
        nav.recreate().expect(valid + Screen.Files("valid"))
        nav.expect(valid + invalid + Screen.Files("valid"))
    }

    @Test fun toolsBindOnlyToTheSelectedGuestAndSearchRequiresEveryWord() {
        for (guest in listOf("work", null, "home")) {
            val tools = studioTools(guest)
            assertTrue(Screen.Runbook in tools)
            assertTrue(Screen.Terminal in tools)
            assertEquals(listOfNotNull(guest?.let { Screen.Files(it) }), tools.filterIsInstance<Screen.Files>())
            assertEquals(listOf(Screen.Packages(guest)), tools.filterIsInstance<Screen.Packages>())
        }
        val label = "Linux VM · Alpine"
        assertTrue(matchesTool("alpine LINUX", label))
        assertTrue(matchesTool("  vm   Linux ", label))
        assertFalse(matchesTool("deleted guest", label))
        assertFalse(matchesTool("alpine deleted", label))
    }
}
