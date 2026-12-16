// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import java.io.ByteArrayOutputStream
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class TerminalInputTest {
    @Test fun bracketedUnicodePasteSurvivesBlockedWriterAndReusedBuffers() = runBlocking {
        val queue = TerminalInput()
        val output = ByteArrayOutputStream()
        val payload = ("\u001B[200~" + "عربي🙂中".repeat(140_000) + "\u001B[201~\r").toByteArray()
        val gate = CompletableDeferred<Unit>()
        val received = CompletableDeferred<Unit>()
        val writer = launch(start = CoroutineStart.UNDISPATCHED) {
            queue.drain { batch ->
                gate.await()
                assertTrue(batch.size <= 16384)
                output.write(batch)
                if (output.size() >= payload.size) received.complete(Unit)
            }
        }
        // Split inside UTF-8 code points. Overwrite caller storage immediately.
        val scratch = ByteArray(257)
        var pos = 0
        while (pos < payload.size) {
            val size = minOf(scratch.size, payload.size - pos)
            payload.copyInto(scratch, 0, pos, pos + size)
            assertTrue(queue.offer(if (size == scratch.size) scratch else scratch.copyOf(size)))
            pos += size
        }
        gate.complete(Unit)
        withTimeout(5000) { received.await() }
        queue.close()
        writer.join()
        assertArrayEquals(payload, output.toByteArray())
    }

    @Test fun overCapacityIsAtomicAndClosingWakesConsumer() = runBlocking {
        val queue = TerminalInput(4)
        assertTrue(queue.offer(byteArrayOf(0, 1, 2)))
        assertFalse(queue.offer(byteArrayOf(3, 4)))
        assertTrue(queue.offer(byteArrayOf(5)))
        val output = ByteArrayOutputStream()
        val writer = launch(start = CoroutineStart.UNDISPATCHED) { queue.drain { output.write(it) } }
        assertArrayEquals(byteArrayOf(0, 1, 2, 5), output.toByteArray())
        queue.close()
        queue.close()
        withTimeout(5000) { writer.join() }
        assertFalse(queue.offer(byteArrayOf(6)))
    }

    @Test fun fullPageAndPartialTailTransferOwnershipWithoutAliasing() = runBlocking {
        val page = 16384
        for (size in listOf(1, 63, 64, 65, page - 1, page, page + 1, 2 * page, 2 * page + 1)) {
            val bytes = ByteArray(size) { (it * 17).toByte() }
            val queue = TerminalInput(size)
            val expected = bytes.copyOf()
            assertTrue(queue.offer(bytes))
            assertFalse(queue.offer(byteArrayOf(-1)))
            bytes.fill(0)
            val result = ByteArrayOutputStream()
            queue.drain { batch ->
                result.write(batch)
                batch.fill(0)
                if (result.size() == size) queue.close()
            }
            assertArrayEquals(expected, result.toByteArray())
        }
    }

    @Test fun noLostWakeupsAcrossConcurrentBursts() = runBlocking {
        withTimeout(5000) {
            val queue = TerminalInput()
            val arrived = CompletableDeferred<Unit>()
            val writer = launch(Dispatchers.Default) {
                var index = 0
                queue.drain { batch ->
                    batch.forEach { assertEquals((index++).toByte(), it) }
                    if (index == 100_000) arrived.complete(Unit)
                }
            }
            repeat(100_000) { assertTrue(queue.offer(byteArrayOf(it.toByte()))) }
            arrived.await()
            queue.close()
            writer.join()
        }
    }
}
