// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import org.junit.Assert.*
import org.junit.Test

class WorkspaceLinkTest {
    private val tickets = mutableListOf<WorkspaceLink.Ticket<String>>()
    private val released = mutableListOf<Int>()
    private val timers = mutableListOf<() -> Unit>()
    private var available = true
    private var owner: String? = null
    private var failed = false
    private val link = WorkspaceLink<String, Int>(
        register = {
            tickets += it
            WorkspaceLink.Registration(tickets.size, available)
        },
        unbind = { released.add(it) },
        schedule = { callback ->
            timers.add(callback)
            val ignore: () -> Unit = {}
            ignore // Replay even cancelled callbacks to prove stale work is inert.
        },
        state = { attached, error -> owner = attached; failed = error },
    )

    @Test fun missingCallbackGetsAVisibleRetryAndAnOldLeaseCannotDisplaceANewOne() {
        link.foreground()
        timers.single().invoke()
        assertTrue(failed)
        assertEquals(listOf(1), released)
        link.retry()
        tickets.last().ready("new")
        tickets.first().ready("old")
        tickets.first().detached()
        tickets.first().failed(true)
        timers.forEach { it() }
        assertFalse(failed)
        assertEquals("new", owner)
        assertEquals(2, tickets.size)
    }

    @Test fun rotationAndPickerNeverRunAStaleWatchdog() {
        link.foreground()
        val ticket = tickets.single()
        link.background()
        link.foreground()
        timers.first().invoke()
        ticket.ready("owner")
        link.background()
        assertEquals("owner", owner)
        assertTrue(released.isEmpty())
        link.close()
        ticket.ready("expired")
        link.foreground()
        assertNull(owner)
        assertEquals(listOf(1), released)
        assertEquals(1, tickets.size)
    }

    @Test fun disconnectedPlatformMayRestoreOrTimeoutButNeverRunsTwoBindings() {
        link.foreground()
        val ticket = tickets.single()
        ticket.ready("a")
        ticket.detached()
        assertNull(owner)
        ticket.ready("b")
        timers.toList().forEach { it() }
        assertEquals("b", owner)
        ticket.detached()
        timers.last().invoke()
        assertTrue(failed)
        assertEquals(1, tickets.size)
        assertEquals(listOf(1), released)
    }

    @Test fun bindingDeathGetsOneAutomaticRecoveryUntilAConnectionSucceeds() {
        link.foreground()
        tickets.single().failed(true)
        tickets.last().failed(true)
        assertEquals(2, tickets.size)
        assertTrue(failed)
        link.retry()
        tickets.last().ready("c")
        tickets.last().failed(true)
        assertEquals(4, tickets.size)
        assertEquals(listOf(1, 2, 3), released)
    }

    @Test fun rejectedBindIsVisibleAndInactiveWindowNeverSpawnsAnotherBinding() {
        available = false
        link.foreground()
        assertTrue(failed)
        assertTrue(timers.isEmpty())
        link.background()
        link.retry()
        tickets[0].ready("old")
        assertNull(owner)
        assertEquals(1, tickets.size)
        assertEquals(listOf(1), released)
    }

    @Test fun notificationPermissionOnlyFollowsAnExplicitTapOnNewerAndroid() {
        assertEquals(NotificationRoute.Settings, notificationRoute(32, false, false))
        assertEquals(NotificationRoute.Settings, notificationRoute(35, false, true))
        assertEquals(NotificationRoute.Settings, notificationRoute(35, true, false))
        assertEquals(NotificationRoute.Request, notificationRoute(33, false, false))
    }
}
