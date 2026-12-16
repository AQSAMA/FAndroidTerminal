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
}
