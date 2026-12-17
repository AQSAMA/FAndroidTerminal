// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.linux.GuestPackage
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import org.junit.Assert.*
import org.junit.Test

class PackageWorkTest {
    private val debian = LinuxEnvironment("d", "Dev", state = "Ready")
    private val ubuntu = debian.copy(id = "u", distribution = "ubuntu", name = "Dev")
    private val alpine = debian.copy(id = "a", distribution = "alpine")
    private val guests = listOf(debian, ubuntu, alpine).associateBy { it.id }
    private val update = GuestPackage("git", "1", "2", "arm64", "main", true)
    private val install = GuestPackage("zip", null, "2", "all", "main")
    private val installed = GuestPackage("curl", "1", "1", "aarch64", "main")

    @Test fun mixedSelectionKeepsNamesArchitecturesAndExplicitOmissions() {
        val rows = linkedMapOf(
            debian.packageKey(update) to update,
            ubuntu.packageKey(update) to update,
            debian.packageKey(install) to install,
            alpine.packageKey(installed) to installed,
        )
        val plans = PackagePlan.options(rows.keys.toList(), rows, guests).associateBy { it.intent }
        val add = plans.getValue(PackageIntent.Install)
        val refresh = plans.getValue(PackageIntent.Update)
        val remove = plans.getValue(PackageIntent.Remove)
        assertEquals(mapOf("d" to listOf("zip")), add.groups)
        assertEquals(mapOf("d" to listOf("git:arm64"), "u" to listOf("git:arm64")), refresh.groups)
        assertEquals(refresh.groups + ("a" to listOf("curl")), remove.groups)
        assertEquals(listOf(3, 2, 1), listOf(add.omitted, refresh.omitted, remove.omitted))
        assertTrue(plans.values.none { plan -> plan.groups.values.any { it.isEmpty() } })
    }

    @Test fun alpineNeverTurnsSelectionIntoWholeGuestUpgrade() {
        val rows = mapOf("a|git" to update)
        val plan = PackagePlan.options(rows.keys.toList(), rows, guests).single()
        assertEquals(PackageIntent.Remove, plan.intent)
        val full = PackagePlan.allUpdates(setOf("a"))
        assertEquals(PackageIntent.UpdateAll, full.intent)
        assertEquals(mapOf("a" to emptyList<String>()), full.groups)
        assertFalse(full.canApply(guests, emptySet(), false, emptyMap(), mapOf("a" to "Complete")))
        assertTrue(full.canApply(guests, emptySet(), false, full.groups, mapOf("a" to "Complete")))
    }

    @Test fun staleSelectionsDoNotBecomeRequestsForUnknownPackages() {
        val selected = listOf("d|git:arm64", "u|git:arm64")
        val good = selected.associateWith { update }
        assertTrue(PackagePlan.options(selected, good - selected[0], guests).isEmpty())
        assertTrue(PackagePlan.options(selected, good, guests - "d").isEmpty())
        assertTrue(PackagePlan.options(selected, good + (selected[0] to update.copy(architecture = "armhf")), guests).isEmpty())
        assertTrue(PackagePlan.options(selected + selected.first(), good, guests).isEmpty())
        val oversized = List(101) { "d|p$it" }
        assertTrue(PackagePlan.options(oversized, oversized.associateWith { install.copy(name = it.substringAfter('|')) }, guests).isEmpty())
    }

    @Test fun importsUseOnlyNamesAndOneExplicitTarget() {
        val imported = PackagePlan.imported(debian, "git:arm64\t1 → 2\tother guest\nzip git:arm64")
        assertEquals(mapOf("d" to listOf("git:arm64", "zip")), imported.groups)
        for (value in listOf("--force", "git;id", " ", "git:arm64")) {
            assertThrows(IllegalArgumentException::class.java) { PackagePlan.imported(alpine, value) }
        }
    }

    @Test fun allTargetsMustStillBePresentIdleAndExclusivelyAvailable() {
        val plan = PackagePlan.allUpdates(setOf("d", "u"))
        val done = mapOf("d" to "Complete", "u" to "Complete")
        assertTrue(plan.canApply(guests, setOf("a"), false, plan.groups, done))
        assertFalse(plan.canApply(guests, setOf("u"), false, plan.groups, done))
        assertFalse(plan.canApply(guests - "u", emptySet(), false, plan.groups, done))
        assertFalse(plan.canApply(guests, emptySet(), true, plan.groups, done))
        assertFalse(plan.canApply(guests + ("d" to debian.copy(state = "Deleting")),
            emptySet(), false, plan.groups, done))
    }

    @Test fun oldReviewCannotRescueACancelledOrRejectedBatch() {
        val plan = PackagePlan.imported(debian, "zip git:arm64")
        val good = mapOf("d" to "Complete")
        assertTrue(plan.canApply(guests, emptySet(), false, plan.groups, good))
        for (status in listOf("Cancelled", "Pending", "Failed")) {
            assertFalse(plan.canApply(guests, emptySet(), false, plan.groups, mapOf("d" to status)))
        }
        assertFalse(plan.canApply(guests, emptySet(), false, plan.groups, good + ("u" to "Complete")))
        assertFalse(plan.canApply(guests, emptySet(), false,
            mapOf("d" to listOf("git:arm64", "zip")), good))
    }

    @Test fun missingPackageWordingRequiresAnActualManagerFailure() {
        val failed = "Package command exited 100. Review package output."
        val apt = "Reading package lists…\nE: Unable to locate package git"
        val apk = "ERROR: unable to select packages:\n  zip (no such package):\n    required by: world[zip]"
        assertTrue(packageMissingDiagnostic(failed, apt))
        assertTrue(packageMissingDiagnostic(failed, "E: Package 'zip' has no installation candidate"))
        assertTrue(packageMissingDiagnostic("Package command exited 1", apk))
        assertFalse(packageMissingDiagnostic("Complete", apt))
        assertFalse(packageMissingDiagnostic("Cancelled", apt))
        assertFalse(packageMissingDiagnostic("Close this environment’s sessions", apt))
        assertFalse(packageMissingDiagnostic(failed, "E: Could not get lock"))
        assertFalse(packageMissingDiagnostic(failed, "Unrelated text mentioning Unable to locate package git"))
        assertFalse(packageMissingDiagnostic(failed, "zip (no such package):"))
        assertFalse(packageMissingDiagnostic(failed, null))
    }

    @Test fun packageRecoveryFindsTheExactOffscreenHeaderInEitherLayout() {
        val sections = linkedMapOf(
            "a" to PackageCatalogRows(true, 450, 120), // paged, includes Load more
            "b" to PackageCatalogRows(false, null, 20), // header only
            "c" to PackageCatalogRows(true, null, 20), // loading row
            "d" to PackageCatalogRows(true, 0, 20), // empty row
            "e" to PackageCatalogRows(true, 3, 20), // fully shown
            "f" to PackageCatalogRows(true, 1, 20),
        )
        assertEquals(123, packageCatalogHeaderIndex(sections, "b", showScopeRow = true))
        assertEquals(131, packageCatalogHeaderIndex(sections, "f", showScopeRow = false))
        assertEquals(132, packageCatalogHeaderIndex(sections, "f", showScopeRow = true))
        assertNull(packageCatalogHeaderIndex(sections, "missing", showScopeRow = true))
    }
}
