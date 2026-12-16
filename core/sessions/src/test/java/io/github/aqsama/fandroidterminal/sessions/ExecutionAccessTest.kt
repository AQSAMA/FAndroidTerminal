// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import io.github.aqsama.fandroidterminal.runtime.AndroidShell
import io.github.aqsama.fandroidterminal.runtime.ExecutionMode
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExecutionAccessTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun androidAndDedicatedTransportsNeverProbeRoot() = runTest {
        val base = AndroidShell.specification(temp.root, temp.newFolder())
        val shared = "/storage/shared"
        val ordinary = androidEntry(ExecutionMode.Android, base, shared) { throw AssertionError("su") }
        assertEquals(base.copy(cwd = shared), ordinary)
        for (mode in listOf(ExecutionMode.Shizuku, ExecutionMode.PRoot, ExecutionMode.Chroot)) {
            val failure = runCatching { androidEntry(mode, base, shared) { throw AssertionError("su") } }
            assertTrue(failure.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test fun explicitRootCannotFallBackOnDenialOrInterpolateAPath() = runTest {
        val base = AndroidShell.specification(temp.root, temp.newFolder())
        val rejected = IllegalStateException("denied")
        val attempt = runCatching { androidEntry(ExecutionMode.Root, base, null) { throw rejected } }
        assertSame(rejected, attempt.exceptionOrNull())
        val spec = androidEntry(ExecutionMode.Root, base, "/one's shared") { "/system/bin/su" }
        assertEquals("/system/bin/su", spec.executable)
        assertTrue(spec.arguments.last().startsWith("cd '/one'\\''s shared' && exec /system/bin/env -i "))
        assertEquals(base.environment, spec.environment)
    }

    @Test fun permissionCallbacksAreIsolatedAndOnlyFirstAnswerWins() = runTest {
        val old = ShizukuRequest()
        val abandoned = async { old.await() }
        abandoned.cancelAndJoin()
        val next = ShizukuRequest()
        next.respond(old.code, true)
        next.respond(next.code, false)
        next.respond(next.code, true)
        assertEquals("Shizuku authorization denied", runCatching { next.await() }.exceptionOrNull()?.message)
        val granted = ShizukuRequest()
        granted.respond(granted.code, true)
        granted.await()
    }

    @Test fun silenceIsNotAuthorization() = runTest {
        val pending = ShizukuRequest()
        assertEquals("Shizuku authorization timed out", runCatching { pending.await() }.exceptionOrNull()?.message)
    }

    @Test fun remoteUidMustMatchTheProviderAndTheForegroundDecision() {
        verifyProvider(2000, 2000, 2000)
        verifyProvider(0, 0, 0)
        assertThrows(IllegalStateException::class.java) { verifyProvider(2000, 2000, 0) }
        assertThrows(IllegalStateException::class.java) { verifyProvider(2000, 0, 0) }
        assertThrows(IllegalStateException::class.java) { verifyProvider(0, 2000, 0) }
        assertThrows(IllegalStateException::class.java) { verifyProvider(-1, -1, -1) }
    }
}
