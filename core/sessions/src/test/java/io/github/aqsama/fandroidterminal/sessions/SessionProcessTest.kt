// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import io.github.aqsama.fandroidterminal.runtime.SessionTransport
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class SessionProcessTest {
    private class Child : SessionTransport {
        var closeCount = 0
        val exit = CompletableDeferred<Int>()
        val reaped = CompletableDeferred<Unit>()
        override suspend fun read(buffer: ByteArray): Int = awaitCancellation()
        override suspend fun write(bytes: ByteArray) = awaitCancellation()
        override fun resize(rows: Int, columns: Int, widthPixels: Int, heightPixels: Int) = Unit
        override suspend fun awaitExit() = exit.await()
        override suspend fun awaitClosed() = reaped.await()
        override fun close() { closeCount++ }
    }

    @Test fun closeDuringOpenKeepsGuestOwnedUntilReturnedChildIsReaped() = runTest {
        val process = SessionProcess(this)
        val pending = CompletableDeferred<SessionTransport>()
        val child = Child()
        var launched = false
        var occupied = true
        process.start({ pending.await() }, { launched = true }, { throw it })
        process.afterReap { occupied = false }
        process.stop()
        assertTrue(occupied)
        pending.complete(child)
        testScheduler.runCurrent()
        assertFalse(launched)
        assertEquals(1, child.closeCount)
        assertTrue(occupied)
        child.reaped.complete(Unit)
        testScheduler.runCurrent()
        assertFalse(occupied)
    }

    @Test fun aFailedPendingOpenReleasesTheLeaseWithoutWaitingOnNothing() = runTest {
        val process = SessionProcess(this)
        val pending = CompletableDeferred<SessionTransport>()
        var failures = 0
        var release = 0
        process.start({ pending.await() }, { fail("Unexpected launch") }, { failures++ })
        process.afterReap { release++ }
        process.stop()
        pending.completeExceptionally(IOException("Could not open PTY"))
        testScheduler.runCurrent()
        assertEquals(1, release)
        assertEquals(0, failures)
    }

    @Test fun hangupIsImmediateButReleaseWaitsForReapAndDoesNotDependOnExitObserver() = runTest {
        val process = SessionProcess(this)
        val child = Child()
        var driving = true
        var opened = false
        var release = 0
        process.start({ child }, {
            opened = true
            try { it.awaitExit() } finally { driving = false }
        }, { throw it })
        testScheduler.runCurrent()
        assertTrue(opened)
        process.afterReap { release++ }
        process.stop()
        process.stop()
        testScheduler.runCurrent()
        assertFalse(driving)
        assertEquals(1, child.closeCount)
        child.exit.complete(-1)
        testScheduler.runCurrent()
        assertEquals(0, release)
        child.reaped.complete(Unit)
        testScheduler.runCurrent()
        process.stop()
        assertEquals(1, release)
        assertEquals(1, child.closeCount)
    }

    @Test fun failureToProveReapingDoesNotReleaseTheLease() = runTest {
        val process = SessionProcess(this)
        val child = Child()
        var released = false
        process.start({ child }, { it.awaitExit() }, { throw it })
        process.afterReap { released = true }
        process.stop()
        child.reaped.completeExceptionally(IOException("Cannot verify termination"))
        testScheduler.runCurrent()
        assertFalse(released)
    }

    @Test fun aNaturallyExitedSessionCanBeRemovedImmediatelyAfterReaping() = runTest {
        val process = SessionProcess(this)
        val child = Child()
        process.start({ child }, { it.awaitExit() }, { throw it })
        child.exit.complete(0)
        child.reaped.complete(Unit)
        testScheduler.runCurrent()
        assertEquals(1, child.closeCount)
        var released = false
        process.afterReap { released = true }
        assertTrue(released)
    }
}
