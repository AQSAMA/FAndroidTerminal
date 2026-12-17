// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PtyDeviceTest {
    @Test fun androidShellHasATerminalAndReturnsItsExitStatus() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val base = AndroidShell.specification(context.filesDir, context.cacheDir)
        val process = PtyTransport.open(base.copy(arguments = listOf("/system/bin/sh", "-c", "test -t 0 && test -t 1 && stty size; exit 23")), 31, 97)
        try {
            val text = ByteArrayOutputStream()
            withTimeout(8000) {
                val bytes = ByteArray(3)
                while (true) { val count = process.read(bytes); if (count < 0) break; text.write(bytes, 0, count) }
                assertEquals(23, process.awaitExit())
            }
            assertTrue(text.toString(), text.toString().contains("31 97"))
            process.close() // idempotent cleanup
        } finally { process.close() }
    }

    @Test fun supplementaryCharactersSurviveArgvAndSplitPtyReads() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val spec = AndroidShell.specification(context.filesDir, context.cacheDir)
        val sample = "بغداد 📚 中文"
        val process = PtyTransport.open(spec.copy(arguments = listOf(spec.executable, "-c", "printf %s \"\$1\"", "sh", sample)))
        try {
            val data = ByteArrayOutputStream()
            withTimeout(8000) {
                val bytes = ByteArray(2)
                while (true) {
                    val n = process.read(bytes)
                    if (n < 0) break
                    data.write(bytes, 0, n)
                }
                assertEquals(0, process.awaitExit())
            }
            assertArrayEquals(sample.toByteArray(), data.toByteArray())
        } finally { process.close() }
    }
}
