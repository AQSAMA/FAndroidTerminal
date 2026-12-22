// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class NoteOutputTest {
    private fun NoteOutput.feed(value: String) = value.toByteArray().let { append(it, it.size) }

    @Test fun aPartialReadIsNotACompleteResultEvenIfItFitsTheBuffer() = runTest {
        val note = NoteOutput(this)
        note.feed("prefix")
        note.finish(complete = false)
        note.feed("untrusted late append")
        note.finish()
        assertEquals(NotePreview("prefix", truncated = true), note.output.value)
    }

    @Test fun decodesSplitCharactersAndControlsWithoutShowingEscapePayloads() = runTest {
        val note = NoteOutput(this)
        val stream = "أ\u001b[1;31mب🐚\u001b[0m\r\n" +
            "\u001b]52;c;private\u0007\u001b]8;;https://example.org\u001b\\label\u001b]8;;\u001b\\" +
            "\u001bPpayload\u001b\\\u001b_Gimage\u001b\\\u001b(B" +
            "\u009b1m\u009dhidden\u009c\u0000\u202e!\u2066"
        stream.toByteArray().forEach { note.append(byteArrayOf(it), 1) }
        note.finish()
        assertEquals("أب🐚\nlabel!", note.output.value.text)
    }

    @Test fun boundedTailDoesNotStartWithHalfAnEmojiAndHandlesASingleLargeRead() = runTest {
        val note = NoteOutput(this)
        val suffix = "a".repeat(12 * 1024 - 2) + "x"
        note.feed("z".repeat(65535) + "🐚" + suffix)
        note.finish()
        assertEquals(suffix, note.output.value.text)
        assertEquals(true, note.output.value.truncated)
    }

    @Test fun fragmentedProgressAndBackspaceDoNotCorruptSurrogatePairs() = runTest {
        val note = NoteOutput(this)
        note.feed("first\r")
        note.feed("\nwait\r")
        note.feed("\u001b[32mdone🐚\b!")
        note.finish()
        assertEquals("first\ndone!", note.output.value.text)
    }

    @Test fun invalidBytesAndUnfinishedCharactersAreFlushedAtExit() = runTest {
        val note = NoteOutput(this)
        note.append(byteArrayOf(0x9d.toByte()), 1)
        note.feed("not text")
        note.append(byteArrayOf(0x9c.toByte(), 0xff.toByte(), 65, 0xf0.toByte(), 0x9f.toByte()), 5)
        note.finish()
        assertEquals("\ufffdA\ufffd", note.output.value.text)
    }

    @Test fun updatesAreCoalescedButExitIsSynchronousAndLateReadsAreDropped() = runTest {
        val note = NoteOutput(this)
        repeat(50) { note.feed("x") }
        testScheduler.advanceTimeBy(50)
        assertEquals("", note.output.value.text)
        testScheduler.advanceTimeBy(200)
        val batch = "x".repeat(50)
        assertEquals(batch, note.output.value.text)
        note.feed("end")
        assertEquals(batch, note.output.value.text)
        note.finish()
        assertEquals(batch + "end", note.output.value.text)
        note.feed("late")
        testScheduler.advanceUntilIdle()
        assertEquals(batch + "end", note.output.value.text)
        note.close()
        assertEquals("", note.output.value.text)
    }

    @Test fun closeClearsPublishedDataAndDiscardsAnyScheduledUpdate() = runTest {
        val note = NoteOutput(this)
        note.feed("one")
        testScheduler.advanceUntilIdle()
        assertEquals("one", note.output.value.text)
        note.feed("two")
        note.close()
        note.feed("three")
        note.finish()
        testScheduler.advanceUntilIdle()
        assertEquals("", note.output.value.text)
    }
}
