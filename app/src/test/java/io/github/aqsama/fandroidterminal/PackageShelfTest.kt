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

    @Test fun blockedReviewReturnsToItsOriginalBasketAndRequiresFreshMetadataAndSimulation() {
        val shelf = PackageShelf(owner)
        val source = Screen.Packages(null, "archive")
        val guests = listOf(guest, other).associateBy { it.id }
        val old = catalogs + (other.id to PackageSnapshot(listOf(row), 12L))
        assertTrue(shelf.add(owner, null, guest, row))
        assertTrue(shelf.add(owner, null, other, row))
        val checks = shelf.selection(owner, source.environmentId)
        val selected = checks.keys.toList()
        val matching = selectedRows(selected, checks) { old.getValue(it).packages }
        val plan = PackagePlan.options(selected, matching, guests).single()
        assertEquals(mapOf(guest.id to listOf("zip:arm64"), other.id to listOf("zip:arm64")), plan.groups)
        val completed = guests.keys.associateWith { "Complete" }
        fun canReview(shown: Map<String, PackageSnapshot>, latest: Map<String, PackageSnapshot> = shown) =
            shelf.canReview(owner, source.environmentId, checks, plan, shown, latest)

        assertTrue(canReview(old))
        assertTrue(plan.canApply(guests, emptySet(), false, plan.groups, completed))
        shelf.observe(owner, guests.keys, setOf(other.id), old)
        assertFalse(canReview(old))
        assertFalse(plan.canApply(guests, setOf(other.id), false, plan.groups, completed))

        val nav = Navigator(listOf(source))
        val point = requireNotNull(ToolReturn.from(source, other.id, keepPackageScope = true))
        assertEquals(other.id, point.id)
        nav.home()
        nav.push(point.screen)
        assertEquals(source, nav.current)
        assertSame(checks, shelf.selection(owner, (nav.current as Screen.Packages).environmentId))
        assertTrue(shelf.selection(owner, other.id).isEmpty())
        assertNull(ToolReturn.from(Screen.Packages(guest.id, source.query), other.id, keepPackageScope = true))
        shelf.observe(owner, guests.keys, emptySet(), old)
        assertTrue(shelf.needsRead(owner, other.id, old.getValue(other.id)))
        assertFalse(shelf.needsRead(owner, guest.id, old.getValue(guest.id)))
        assertFalse(canReview(old)) // releasing the owner and keeping the selection do not refresh the snapshot

        val fresh = old + (other.id to old.getValue(other.id).copy(readAt = 13L))
        shelf.observe(owner, guests.keys, emptySet(), fresh)
        assertFalse(canReview(old, fresh))
        assertTrue(canReview(fresh))
        // Reading the local list invalidates the old reviewed names, even if old outcomes still look complete.
        assertFalse(plan.canApply(guests, emptySet(), false, plan.groups - other.id, completed))
        assertTrue(plan.canApply(guests, emptySet(), false, plan.groups, completed))
    }

    @Test fun retainedReviewRequiresAnExactFreshLocalSnapshotBeforeANewReview() {
        val shelf = PackageShelf(owner)
        shelf.add(owner, guest.id, guest, row)
        val selection = shelf.selection(owner, guest.id)
        val guests = mapOf(guest.id to guest)
        val plan = PackagePlan.options(listOf(key), mapOf(key to row), guests).single()
        val source = PackageReviewSource(plan, selection, guests, selection)
        assertFalse(shelf.rememberRecovery("unrelated", guest.id, source, guests, setOf(guest.id), catalogs))
        assertFalse(shelf.rememberRecovery(owner, guest.id, source, guests, setOf(other.id), catalogs))
        assertTrue(shelf.rememberRecovery(owner, guest.id, source, guests, setOf(guest.id), catalogs))
        val recovery = requireNotNull(shelf.recovery(owner, guest.id))
        assertNull(shelf.recovery(owner, null))
        assertTrue(recovery.needsRead(guest.id, snapshot, stale = false))
        val detailsOnly = snapshot.copy(packages = listOf(row.copy(description = "new details")))
        assertTrue(recovery.needsRead(guest.id, detailsOnly, stale = false))
        val fresh = snapshot.copy(readAt = 11L)
        assertFalse(recovery.needsRead(guest.id, fresh, stale = false))
        assertTrue(recovery.needsRead(guest.id, fresh, stale = true))
        assertTrue(recovery.rowsStillMatch(guests, mapOf(guest.id to fresh)))
        val installed = fresh.copy(packages = listOf(row.copy(installed = "2")))
        assertFalse(recovery.rowsStillMatch(guests, mapOf(guest.id to installed)))
        assertFalse(source.matches(mapOf(guest.id to guest.copy(release = "14")), selection))
        assertFalse(source.matches(mapOf(other.id to other), selection))
        assertNotSame(plan, recovery.source.plan.freshReview())
        assertEquals(plan.groups, recovery.source.plan.freshReview().groups)
        shelf.remove(owner, guest.id, key)
        shelf.add(owner, guest.id, guest, row)
        assertNull(shelf.recovery(owner, guest.id)) // same checked names, different selection identity
        shelf.bind("new-service")
        assertNull(shelf.recovery("new-service", guest.id))
    }

    @Test fun retainedImportedReviewAlsoNeedsALocalReadWhenNoCatalogWasLoaded() {
        val shelf = PackageShelf(owner)
        val guests = mapOf(guest.id to guest)
        val plan = PackagePlan.imported(guest, "git")
        val source = PackageReviewSource(plan, shelf.selection(owner, guest.id), guests, emptyMap())
        assertTrue(shelf.rememberRecovery(owner, guest.id, source, guests, guests.keys, emptyMap()))
        val recovery = requireNotNull(shelf.recovery(owner, guest.id))
        assertTrue(recovery.needsRead(guest.id, null, stale = true))
        assertFalse(recovery.needsRead(guest.id, snapshot, stale = false))
        assertTrue(recovery.rowsStillMatch(guests, catalogs))
        shelf.observe(owner, emptySet(), emptySet(), emptyMap())
        assertNull(shelf.recovery(owner, guest.id))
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
