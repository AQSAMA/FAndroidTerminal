// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import org.junit.Assert.*
import org.junit.Test

class ServiceOwnershipTest {
    @Test fun foregroundStartCanEndOnlyWhenSessionsLaunchesAndOperationsAreAllIdle() {
        val idle = ServiceWork(sessions = 0, launching = 0, operation = false)
        assertTrue(idle.canReleaseForeground)
        assertFalse(idle.copy(sessions = 1).canReleaseForeground)
        assertFalse(idle.copy(launching = 1).canReleaseForeground)
        assertFalse(idle.copy(operation = true).canReleaseForeground)
    }

    @Test fun pendingLaunchesReserveSlotsBeforeTheirTransportsExist() {
        val oneLeft = ServiceWork(SessionManager.LIMIT - 1, 0, true)
        assertTrue(oneLeft.canQueueSession)
        assertFalse(oneLeft.copy(launching = 1).canQueueSession)
    }

    @Test fun pendingAutomaticStartupCannotOvertakeGuestMutations() {
        assertFalse(canStartGuest("mine", emptySet(), emptySet(), ready = false))
        assertFalse(canStartGuest("mine", setOf("mine"), emptySet(), ready = true))
        assertFalse(canStartGuest("mine", setOf("workspace-backup"), emptySet(), ready = true))
        assertFalse(canStartGuest("mine", emptySet(), setOf("mine"), ready = true))
        assertTrue(canStartGuest("mine", setOf("other"), setOf("other"), ready = true))
    }

    @Test fun explicitEmptyPlanOverridesGlobalWhileAbsentFieldsInherit() {
        val snapshot = mapOf("profile.global" to "git curl", "profile.alpine" to "",
            "shell.global" to "/bin/sh", "directory.debian" to "/srv", "directory.global" to "/root")
        assertEquals(GuestDefaultValues("", "/bin/sh", "/root"), GuestDefaultsPolicy.resolve(snapshot, "alpine"))
        assertEquals(GuestDefaultValues("git curl", "/bin/sh", "/srv"), GuestDefaultsPolicy.resolve(snapshot, "debian"))
        assertNull(GuestDefaultsPolicy.read(snapshot, "alpine").shell)
    }

    @Test fun invalidLegacyDefaultsCannotReachShellOrPackageManager() {
        val snapshot = mapOf("profile.global" to "git", "profile.ubuntu" to "--bad",
            "shell.ubuntu" to "sh", "directory.ubuntu" to 123)
        assertEquals(GuestDefaultValues("git", null, "/root"), GuestDefaultsPolicy.resolve(snapshot, "ubuntu"))
        assertThrows(IllegalArgumentException::class.java) {
            GuestDefaultsPolicy.validated("ubuntu", GuestDefaultValues("git; cat", null, null))
        }
        assertThrows(IllegalArgumentException::class.java) {
            GuestDefaultsPolicy.validated("ubuntu", GuestDefaultValues(null, "/bin/sh", "/tmp/\u0000"))
        }
    }
}
