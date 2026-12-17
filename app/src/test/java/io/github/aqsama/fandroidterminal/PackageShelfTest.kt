// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.linux.GuestPackage
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import io.github.aqsama.fandroidterminal.sessions.EnvironmentManager.PackageSnapshot
import org.junit.Assert.*
import org.junit.Test

class PackageShelfTest {
    private val owner = "service"
    private val guest = LinuxEnvironment("d", "Dev", state = "Ready")
    private val other = guest.copy(id = "d2") // duplicate display names are valid
    private val row = GuestPackage("zip", null, "2", "arm64", "main")
    private val key = guest.packageKey(row)
    private val snapshot = PackageSnapshot(listOf(row), 10L)
    private val catalogs = mapOf(guest.id to snapshot)

    @Test fun leavingForATerminalAndReturningToTheSameGuestNeedsNoSavedPackageNames() {
        val workspace = WorkspaceState()
        workspace.bindServiceGeneration(owner, setOf("shell"))
        val shelf = workspace.packageShelf
        val nav = Navigator(listOf(Screen.Packages(guest.id)))
        assertTrue(shelf.add(owner, guest.id, guest, row))
        val point = requireNotNull(ToolReturn.from(Screen.Packages(guest.id, "archive"), guest.id))
        nav.home()
        workspace.bindServiceGeneration(owner, emptySet())
        nav.push(point.screen)
        val target = (nav.current as Screen.Packages).environmentId
        assertEquals(setOf(key), shelf.selection(owner, target).keys)
        assertTrue(nav.savedRoutes().none { row.name in it })
        assertTrue(shelf.selection(owner, other.id).isEmpty())
        assertTrue(WorkspaceState().apply { bindServiceGeneration(owner, emptySet()) }
            .packageShelf.selection(owner, target).isEmpty())

        workspace.bindServiceGeneration("replacement", emptySet())
        assertTrue(shelf.selection("replacement", target).isEmpty())
        assertFalse(shelf.add(owner, target, guest, row))
        assertTrue(shelf.add("replacement", target, guest, row))
        shelf.clear(owner, target)
        shelf.observe(owner, emptySet(), emptySet(), emptyMap())
        assertEquals(setOf(key), shelf.selection("replacement", target).keys)
    }

    @Test fun combinedChecksNeverMoveIntoTheGuestChosenByTheSessionReturnBanner() {
        val shelf = PackageShelf(owner)
        val both = setOf(key, other.packageKey(row))
        assertTrue(shelf.add(owner, null, guest, row))
        assertTrue(shelf.add(owner, null, other, row))
        val point = requireNotNull(ToolReturn.from(Screen.Packages(null, "arch"), other.id))
        val target = (point.screen as Screen.Packages).environmentId
        assertEquals(other.id, target)
        assertTrue(shelf.selection(owner, target).isEmpty())
        assertFalse(shelf.add(owner, target, guest, row))
        assertTrue(shelf.add(owner, target, other, row))
        assertEquals(both, shelf.selection(owner, null).keys)
        shelf.observe(owner, setOf(guest.id), emptySet(), catalogs)
        assertTrue(shelf.selection(owner, target).isEmpty())
        val combined = shelf.selection(owner, null)
        assertEquals(both, combined.keys)
        val resolved = selectedRows(combined.keys, combined) { catalogs[it]?.packages.orEmpty() }
        assertTrue(PackagePlan.options(combined.keys.toList(), resolved, mapOf(guest.id to guest)).isEmpty())
        shelf.remove(owner, null, other.packageKey(row))
        assertEquals(setOf(key), shelf.selection(owner, null).keys)
    }

    @Test fun closingOwnersOrLoadingDetailsCannotRefreshAnInUseSnapshotOrApproveAPlan() {
        val shelf = PackageShelf(owner)
        val ready = setOf(guest.id, other.id)
        shelf.observe(owner, ready, setOf(guest.id), catalogs)
        shelf.add(owner, guest.id, guest, row)
        val checks = shelf.selection(owner, guest.id)
        val plan = PackagePlan.options(checks.keys.toList(), mapOf(key to row), mapOf(guest.id to guest)).single()
        fun permitted(shown: Map<String, PackageSnapshot>, latest: Map<String, PackageSnapshot> = shown) =
            shelf.canReview(owner, guest.id, checks, plan, shown, latest)
        assertFalse(permitted(catalogs))
        val details = mapOf(guest.id to snapshot.copy(packages = listOf(row.copy(description = "details"))))
        shelf.observe(owner, ready, emptySet(), details)
        assertFalse(permitted(details))
        assertFalse(permitted(emptyMap()))
        assertFalse(shelf.needsRead(owner, other.id, snapshot))
        val fresh = mapOf(guest.id to snapshot.copy(readAt = 11L))
        shelf.observe(owner, ready, emptySet(), fresh)
        assertFalse(permitted(details, fresh))
        assertTrue(permitted(fresh))
        assertFalse(plan.canApply(mapOf(guest.id to guest), emptySet(), false, emptyMap(), emptyMap()))
        assertFalse(shelf.canReview(owner, guest.id, checks, PackagePlan.allUpdates(setOf(guest.id)), fresh, fresh))
        shelf.remove(owner, guest.id, key)
        shelf.add(owner, guest.id, guest, row)
        assertFalse(permitted(fresh)) // deselect/reselect invalidates the original callback
    }

    @Test fun aNewCatalogCannotInvertAnInstallOrSubstituteAnotherArchitecture() {
        val shelf = PackageShelf(owner)
        val all = row.copy(architecture = "all")
        val alpine = other.copy(distribution = "alpine")
        shelf.add(owner, null, guest, all)
        shelf.add(owner, null, alpine, row)
        val checks = shelf.selection(owner, null)
        val found = selectedRows(checks.keys, checks) { listOf(row.copy(architecture = "armhf"), all) }
        assertEquals(mapOf(guest.packageKey(all) to all), found)
        val check = checks.getValue(guest.packageKey(all))
        assertTrue(check.matches(guest.copy(name = "renamed"), all.copy(candidate = "3")))
        assertFalse(check.matches(guest, all.copy(installed = "2")))
        assertFalse(check.matches(guest, all.copy(updateAvailable = true)))
        assertFalse(check.matches(guest.copy(distribution = "ubuntu"), all))
        assertFalse(check.matches(guest.copy(release = "14"), all))
    }

    @Test fun scopeAndPackageCapsRefuseExcessWithoutEvictingAnyExistingChecks() {
        val shelf = PackageShelf(owner)
        repeat(20) { index ->
            val member = guest.copy(id = "g$index")
            assertTrue(shelf.add(owner, member.id, member, row))
        }
        repeat(MAX_PACKAGE_SELECTION) { assertTrue(shelf.add(owner, null, guest, row.copy(name = "p$it"))) }
        assertFalse(shelf.add(owner, null, guest, row))
        assertFalse(shelf.add(owner, guest.id, guest, row))
        assertEquals(setOf("g0|zip:arm64"), shelf.selection(owner, "g0").keys)
        assertEquals(MAX_PACKAGE_SELECTION, shelf.selection(owner, null).size)
        shelf.clear(owner, null)
        assertFalse(shelf.add(owner, null, guest, row.copy(name = "zip curl")))
        assertFalse(shelf.add(owner, null, guest, row.copy(name = "z".repeat(181))))
        assertTrue(shelf.add(owner, guest.id, guest, row))
        shelf.bind(null)
        assertTrue(shelf.selection(owner, guest.id).isEmpty())
    }
}
