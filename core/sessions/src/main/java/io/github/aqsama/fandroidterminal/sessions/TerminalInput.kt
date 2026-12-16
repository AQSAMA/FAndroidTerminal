// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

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
    // Full pages transfer ownership directly to the writer. The tail remains private
    // until detached under this monitor. No per-byte stream locks or 16 KiB keypresses.
    private val full = ArrayDeque<ByteArray>()
    private var tail = EMPTY
    private var used = 0
    private var queued = 0
    private var stopped = false

    /** A complete callback fits or none of it does. One 1M-character paste fits even in UTF-8. */
    @Synchronized
    fun offer(bytes: ByteArray): Boolean {
        if (stopped) return false
        if (bytes.isEmpty()) return true
        if (bytes.size > capacity - queued) return false
        val wake = queued == 0
        if (bytes.size == 1 && used < tail.size && used + 1 < CHUNK) {
            tail[used++] = bytes[0]
        } else {
            var offset = 0
            while (offset < bytes.size) {
                val copy = minOf(CHUNK - used, bytes.size - offset)
                val required = used + copy
                if (required > tail.size) {
                    val size = maxOf(64, required, 2 * tail.size).coerceAtMost(CHUNK)
                    tail = tail.copyOf(size)
                }
                bytes.copyInto(tail, used, offset, offset + copy)
                offset += copy
                used = required
                if (used == CHUNK) {
                    full.addLast(tail)
                    tail = EMPTY
                    used = 0
                }
            }
        }
        queued += bytes.size
        if (wake) ready.trySend(Unit)
        return true
    }

    @Synchronized
    private fun poll(): ByteArray? {
        val batch = when {
            full.isNotEmpty() -> full.removeFirst()
            used == 0 -> return null
            else -> {
                val bytes = if (used == tail.size) tail else tail.copyOf(used)
                tail = EMPTY
                used = 0
                bytes
            }
        }
        queued -= batch.size
        return batch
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
        full.clear()
        tail = EMPTY
        used = 0
        queued = 0
        ready.close()
    }

    private companion object {
        const val CHUNK = 16 * 1024
        val EMPTY = ByteArray(0)
    }
}
