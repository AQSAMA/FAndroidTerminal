// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import io.github.aqsama.fandroidterminal.runtime.linux.EnvironmentFiles
import java.io.IOException
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GuestPackagesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun reviewIsBoundToOperationNamesAndGuestAndConsumedOnlyOnAdmission() {
        val state = GuestPackages(EnvironmentFiles(temp.newFolder())) { error("Catalog state must not load native libraries") }
        val selected = listOf("git", "curl")
        state.completed("one", "Review removal", selected, null)
        state.verify("one", "Remove", selected)
        assertThrows(IllegalStateException::class.java) { state.verify("one", "Install", selected) }
        assertThrows(IllegalStateException::class.java) { state.verify("one", "Remove", selected.reversed()) }
        assertThrows(IllegalStateException::class.java) { state.verify("two", "Remove", selected) }
        state.verify("one", "Remove", selected)
        state.invalidate("one")
        assertThrows(IllegalStateException::class.java) { state.verify("one", "Remove", selected) }
        for (failure in listOf(CancellationException(), IOException("No space"))) {
            state.completed("one", "Review removal", selected, failure)
            assertThrows(IllegalStateException::class.java) { state.verify("one", "Remove", selected) }
        }
    }

    @Test fun interruptionDependsOnTheActualActionAndCancellationNotItsDisplayText() {
        val state = GuestPackages(EnvironmentFiles(temp.newFolder())) { error("No native calls") }
        val names = listOf("git")
        for (action in listOf("Review", "Review upgrades", "Read", "Refresh", "Details")) {
            state.completed("one", action, names, CancellationException())
            assertFalse(state.results.value.getValue("one").interruptedWrite)
        }
        for (action in listOf("Install", "Remove", "Upgrade", "Repair")) {
            state.completed("one", action, names, CancellationException())
            assertTrue(state.results.value.getValue("one").interruptedWrite)
            state.completed("one", action, names, IOException("Cancelled"))
            assertFalse(state.results.value.getValue("one").interruptedWrite)
        }
    }

    @Test fun selectedAndFullUpgradeKeepTheirSimulationAndApplyArguments() {
        val selected = listOf("git:arm64")
        val change = PackageChange.Upgrade
        assertEquals(listOf("apt-get", "--simulate", "--no-remove", "upgrade"), change.arguments(false, true, emptyList()))
        assertEquals(listOf("apt-get", "--simulate", "--no-remove", "install", "--only-upgrade", "--", "git:arm64"),
            change.arguments(false, true, selected))
        val prefix = listOf("/usr/bin/env", "DEBIAN_FRONTEND=noninteractive", "apt-get", "-y")
        assertEquals(prefix + listOf("--no-remove", "upgrade"), change.arguments(false, false, emptyList()))
        assertEquals(prefix + listOf("--no-remove", "install", "--only-upgrade", "--", "git:arm64"),
            change.arguments(false, false, selected))
        assertEquals(listOf("apk", "upgrade", "--simulate"), change.arguments(true, true, emptyList()))
        assertEquals(listOf("apk", "upgrade"), change.arguments(true, false, emptyList()))
    }

    @Test fun packageChangesNeverApplyAnEmptyInstallOrRemoval() {
        val prefix = listOf("/usr/bin/env", "DEBIAN_FRONTEND=noninteractive", "apt-get", "-y")
        val names = listOf("git", "curl")
        for (change in listOf(PackageChange.Install, PackageChange.Remove)) {
            val apt = if (change == PackageChange.Install) "install" else "remove"
            val apk = if (change == PackageChange.Install) "add" else "del"
            assertThrows(IllegalArgumentException::class.java) { change.arguments(false, false, emptyList()) }
            assertThrows(IllegalArgumentException::class.java) { change.arguments(true, false, emptyList()) }
            val args = if (change == PackageChange.Install) listOf("--no-remove", apt, "--") else listOf(apt, "--")
            assertEquals(listOf("apt-get", "--simulate") + args + names, change.arguments(false, true, names))
            assertEquals(prefix + args + names, change.arguments(false, false, names))
            assertEquals(listOf("apk", apk, "--simulate") + names, change.arguments(true, true, names))
            assertEquals(listOf("apk", apk) + names, change.arguments(true, false, names))
        }
    }

    @Test fun outputIsBoundedAndLateReaderWritesCannotOverwriteTheNextCommand() {
        var now = 0L
        val emitted = mutableListOf<String>()
        val tail = PackageTail({ now }) { emitted += it }
        tail.append("first")
        repeat(1000) { tail.append("a".repeat(100)) }
        assertEquals(listOf("first"), emitted)
        now += 80_000_000L
        tail.append("second")
        assertEquals(12_000, emitted.last().length)
        assertTrue(emitted.last().endsWith("second"))
        tail.finish("x".repeat(20_000) + "ت")
        tail.append("late")
        assertEquals(3, emitted.size)
        assertEquals("x".repeat(11_999) + "ت", emitted.last())
    }

    @Test fun aptCannotTurnAnInstallOrUpdateIntoAnImplicitRemoval() {
        for (change in listOf(PackageChange.Install, PackageChange.Upgrade)) {
            for (preview in listOf(false, true)) {
                val argv = change.arguments(false, preview, listOf("g++", "git-"))
                assertTrue(argv.indexOf("--no-remove") in 1 until argv.indexOf("--"))
                assertEquals(listOf("g++", "git-"), argv.takeLast(2))
            }
        }
    }
}
