// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.os.CancellationSignal
import android.os.OperationCanceledException
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import org.junit.Assert.*
import org.junit.Test

/** Test the grant and descriptor boundaries without binding a service or requiring a real guest. */
class EnvironmentDocumentsProviderTest {
    private val provider = EnvironmentDocumentsProvider()

    @Test fun grantsStayWithinTheChosenDirectoryAndEnvironment() {
        assertTrue(provider.isChildDocument("one:/", "one:/root"))
        assertTrue(provider.isChildDocument("one:/root/", "one:/root//project/file.txt"))
        assertTrue(provider.isChildDocument("one:/root", "one:/root/ملف:1"))
        for (id in listOf("one:/root-other/file.txt", "two:/root/file.txt", "one:/etc/passwd", "one:/root", "one://root/")) {
            assertFalse(id, provider.isChildDocument("one:/root", id))
        }
    }

    @Test fun malformedIdentifiersFailBeforeCheckingGrants() {
        for (id in listOf("one:/root/../etc/passwd", "one:/./root", "one:root", "one:/root/a\nb", "one:/root/" + "x".repeat(4096))) {
            assertThrows(IllegalArgumentException::class.java) { provider.isChildDocument("one:/root", id) }
            assertThrows(IllegalArgumentException::class.java) { provider.isChildDocument(id, "one:/root") }
        }
    }

    @Test fun externalWritesAreRejectedBeforeAccessingStorage() {
        listOf("w", "rw", "rwt", "wa", "wt", "", "R").forEach { mode ->
            val error = assertThrows(FileNotFoundException::class.java) { provider.openDocument("one:/root/file", mode, null) }
            assertTrue(error.message.orEmpty().contains("read-only"))
        }
    }

    @Test fun snapshotHasAHardByteLimitAcrossBulkAndSingleByteWrites() {
        val sink = ByteArrayOutputStream()
        val snapshot = EnvironmentDocumentsProvider.LimitedSnapshot(sink, null, 3L)
        snapshot.write(byteArrayOf(0, 1, 2, 3), 1, 2)
        assertThrows(IllegalStateException::class.java) { snapshot.write(byteArrayOf(7, 8)) }
        snapshot.write(3)
        assertThrows(IllegalStateException::class.java) { snapshot.write(4) }
        assertArrayEquals(byteArrayOf(1, 2, 3), sink.toByteArray())
    }

    @Test fun cancellationStopsBothOpeningAndAnInProgressCopy() {
        val signal = CancellationSignal()
        val sink = ByteArrayOutputStream()
        val snapshot = EnvironmentDocumentsProvider.LimitedSnapshot(sink, signal)
        snapshot.write(1)
        signal.cancel()
        assertThrows(OperationCanceledException::class.java) { provider.openDocument("one:/file", "r", signal) }
        assertThrows(OperationCanceledException::class.java) { snapshot.write(byteArrayOf(2, 3)) }
        assertEquals(1, sink.size())
    }
}
