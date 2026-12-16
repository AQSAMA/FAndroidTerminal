// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.os.DeadObjectException
import androidx.test.platform.app.InstrumentationRegistry
import io.github.aqsama.fandroidterminal.runtime.SessionTransport
import io.github.aqsama.fandroidterminal.sessions.*
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

class SessionTransportFailureTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private enum class Failure { Exit, Resize, Read, Write }

    private class FakeTransport : SessionTransport {
        val failure = CompletableDeferred<Failure>()
        val closes = AtomicInteger()
        @Volatile var failResize = false
        override suspend fun read(buffer: ByteArray): Int {
            if (failure.await() == Failure.Read) throw DeadObjectException()
            awaitCancellation()
        }
        override suspend fun write(bytes: ByteArray) {
            if (failure.await() == Failure.Write) throw DeadObjectException()
        }
        override fun resize(rows: Int, columns: Int, widthPixels: Int, heightPixels: Int) {
            if (failResize) throw DeadObjectException()
        }
        override suspend fun awaitExit(): Int {
            if (failure.await() == Failure.Exit) throw DeadObjectException()
            awaitCancellation()
        }
        override fun close() { closes.incrementAndGet() }
    }

    private fun exercise(point: Failure) = runBlocking {
        val transport = FakeTransport()
        val other = FakeTransport()
        lateinit var manager: SessionManager
        lateinit var session: TerminalSession
        lateinit var sibling: TerminalSession
        instrumentation.runOnMainSync {
            manager = SessionManager(instrumentation.targetContext)
            session = manager.create(transport = { transport })
            sibling = manager.create(transport = { other })
        }
        try {
            withTimeout(5_000) {
                session.status.first { it == SessionStatus.Running }
                sibling.status.first { it == SessionStatus.Running }
            }
            instrumentation.runOnMainSync {
                transport.failure.complete(point)
                when (point) {
                    Failure.Resize -> { transport.failResize = true; session.emulator.resize(30, 90) }
                    Failure.Write -> session.emulator.pasteText("test")
                    else -> Unit
                }
            }
            withTimeout(5_000) { session.status.first { it is SessionStatus.Failed } }
            instrumentation.runOnMainSync {
                assertEquals(1, transport.closes.get())
                assertEquals(0, other.closes.get())
                assertEquals(SessionStatus.Running, sibling.status.value)
                manager.remove(session.id)
                assertSame(sibling, manager.sessions.value.single())
            }
        } finally {
            instrumentation.runOnMainSync { manager.close() }
        }
        assertEquals(1, transport.closes.get())
        assertEquals(1, other.closes.get())
    }

    @Test fun binderDeathDuringExitFailsOnlyItsSession() = exercise(Failure.Exit)
    @Test fun binderDeathDuringResizeFailsOnlyItsSession() = exercise(Failure.Resize)
    @Test fun binderDeathDuringReadFailsOnlyItsSession() = exercise(Failure.Read)
    @Test fun binderDeathDuringWriteFailsOnlyItsSession() = exercise(Failure.Write)
}
