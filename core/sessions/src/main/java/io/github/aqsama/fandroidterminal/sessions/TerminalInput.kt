// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import java.io.ByteArrayOutputStream
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * termlib delivers synchronous byte callbacks on its Handler. Never block it or start
 * a suspended job per keystroke. The single IO consumer drains adjacent bytes together;
 * only the wake-up may be conflated, not the actual input. No timer on the first byte.
 */
internal class TerminalInput(private val capacity: Int = 4 * 1024 * 1024) : AutoCloseable {
    private val ready = Channel<Unit>(Channel.CONFLATED)
    private val chunks = ArrayDeque<ByteArrayOutputStream>()
    private var queued = 0
    private var stopped = false

    /** A complete callback fits or none of it does. One 1M-character paste fits even in UTF-8. */
    @Synchronized
    fun offer(bytes: ByteArray): Boolean {
        if (stopped) return false
        if (bytes.isEmpty()) return true
        if (bytes.size > capacity - queued) return false
        val wake = queued == 0
        var offset = 0
        while (offset < bytes.size) {
            val chunk = chunks.lastOrNull()?.takeIf { it.size() < CHUNK }
                ?: ByteArrayOutputStream((bytes.size - offset).coerceIn(64, CHUNK)).also(chunks::addLast)
            val n = minOf(CHUNK - chunk.size(), bytes.size - offset)
            chunk.write(bytes, offset, n)
            offset += n
        }
        queued += offset
        if (wake) ready.trySend(Unit)
        return true
    }

    @Synchronized
    private fun poll(): ByteArray? {
        val chunk = chunks.removeFirstOrNull() ?: return null
        queued -= chunk.size()
        return chunk.toByteArray()
    }

    suspend fun drain(write: suspend (ByteArray) -> Unit) {
        for (signal in ready) {
            while (true) {
                currentCoroutineContext().ensureActive()
                write(poll() ?: break)
            }
        }
    }

    @Synchronized
    override fun close() {
        stopped = true
        chunks.clear()
        queued = 0
        ready.close()
    }

    private companion object { const val CHUNK = 16 * 1024 }
}
