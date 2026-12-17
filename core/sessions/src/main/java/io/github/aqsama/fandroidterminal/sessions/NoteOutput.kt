// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import java.nio.ByteBuffer
import java.nio.CharBuffer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class NotePreview(val text: String = "", val truncated: Boolean = false) {
    override fun toString() = "NotePreview(redacted)"
}

/** One optional tap on the existing PTY reader, not another reader or a queue of frames. */
internal class NoteOutput(private val scope: CoroutineScope) : AutoCloseable {
    private val latest = MutableStateFlow(NotePreview())
    val output = latest.asStateFlow()
    private var tail: PlainTail? = PlainTail()
    private var pending: Job? = null

    @Synchronized fun append(buffer: ByteArray, count: Int) {
        val target = tail ?: return
        target.append(buffer, count)
        if (pending == null) pending = scope.launch {
            delay(150)
            synchronized(this@NoteOutput) {
                pending = null
                tail?.let { latest.value = it.snapshot() }
            }
        }
    }

    /** Publish even a short command's last fragment before the exit status becomes visible. */
    @Synchronized fun finish(complete: Boolean = true) {
        val target = tail ?: return
        release()
        val final = target.snapshot(end = true)
        latest.value = if (complete) final else final.copy(truncated = true)
    }

    @Synchronized override fun close() {
        release()
        latest.value = NotePreview()
    }

    private fun release() {
        pending?.cancel()
        pending = null
        tail = null
    }
}

/** Lossy text only. Cursor positioning, layout, links and graphics belong to the real emulator. */
private class PlainTail {
    private val decoder = Charsets.UTF_8.newDecoder()
    private val bytes = ByteBuffer.allocate(4096)
    private val chars = CharBuffer.allocate(4096)
    private val text = StringBuilder()
    private var lineStart = 0
    private var truncated = false
    private var carriageReturn = false
    private enum class Mode { Text, Escape, Intermediate, Csi, Payload, PayloadEscape }
    private var mode = Mode.Text

    fun append(source: ByteArray, count: Int) {
        var offset = 0
        while (offset < count) {
            val size = minOf(bytes.remaining(), count - offset)
            bytes.put(source, offset, size)
            offset += size
            decode(end = false)
        }
    }

    fun snapshot(end: Boolean = false): NotePreview {
        if (end) decode(end = true)
        return NotePreview(text.toString(), truncated)
    }

    private fun decode(end: Boolean) {
        bytes.flip()
        while (true) {
            val result = decoder.decode(bytes, chars, end)
            if (end && result.isUnderflow) decoder.flush(chars)
            chars.flip()
            while (chars.hasRemaining()) consume(chars.get())
            chars.clear()
            if (result.isUnderflow) break
            if (result.isError) {
                // A standalone C1 byte can introduce a control sequence even outside UTF-8.
                val first = bytes.get(bytes.position()).toInt() and 255
                bytes.position(bytes.position() + result.length())
                consume(if (first in 0x80..0x9f) first.toChar() else '\ufffd')
            }
        }
        bytes.compact() // keep a split UTF-8 prefix for the next PTY read
        var excess = text.length - 12 * 1024
        if (excess > 0) {
            truncated = true
            if (text[excess].isLowSurrogate()) excess++
            text.delete(0, excess)
            lineStart = (lineStart - excess).coerceAtLeast(0)
        }
    }

    /** Discard OSC/DCS/SOS/PM/APC bodies without buffering them, including across reads. */
    private fun consume(c: Char) {
        when {
            c == '\u0018' || c == '\u001a' || c == '\u009c' -> mode = Mode.Text
            mode == Mode.Payload || mode == Mode.PayloadEscape -> mode = when {
                c == '\u0007' || (mode == Mode.PayloadEscape && c == '\\') -> Mode.Text
                c == '\u001b' -> Mode.PayloadEscape
                else -> Mode.Payload
            }
            c == '\u001b' -> mode = Mode.Escape
            c == '\u009b' -> mode = Mode.Csi
            c == '\u0090' || c == '\u0098' || c in '\u009d'..'\u009f' -> mode = Mode.Payload
            mode == Mode.Escape -> mode = when (c) {
                '[' -> Mode.Csi
                'P', 'X', ']', '^', '_' -> Mode.Payload
                in ' '..'/' -> Mode.Intermediate
                else -> Mode.Text
            }
            mode == Mode.Intermediate -> if (c !in ' '..'/') mode = Mode.Text
            mode == Mode.Csi -> if (c in '@'..'~') mode = Mode.Text
            c == '\r' -> carriageReturn = true
            c == '\n' -> {
                text.append(c)
                lineStart = text.length
                carriageReturn = false
            }
            c == '\b' -> if (text.length > lineStart) {
                text.setLength(text.length - if (text.last().isLowSurrogate()) 2 else 1)
            }
            c != '\t' && (c.isISOControl() || c == '\u061c' || c in '\u200e'..'\u200f' ||
                c in '\u2028'..'\u202e' || c in '\u2066'..'\u206f') -> Unit
            else -> {
                if (carriageReturn) text.setLength(lineStart)
                carriageReturn = false
                text.append(c)
            }
        }
    }
}
