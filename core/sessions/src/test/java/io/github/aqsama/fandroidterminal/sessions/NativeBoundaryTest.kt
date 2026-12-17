// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class NativeBoundaryTest {
    @Test fun loadedLibrariesMustBelongToAnInstalledVariant() {
        val name = "libtermux.so"
        val example = "/data/app/~~abc/io.github.aqsama.fandroidterminal.preview-xyz/lib/arm64/$name"
        assertTrue(NativeBoundary.isPackaged(File(example), name))
        assertTrue(NativeBoundary.isPackaged(File(example.replace(".preview-", "-")), name))
        assertTrue(NativeBoundary.isPackaged(File(example.replace("arm64", "x86_64")), name))
        assertFalse(NativeBoundary.isPackaged(File(example.replace("data/app", "sdcard")), name))
        assertFalse(NativeBoundary.isPackaged(File(example.replace(".preview-", ".other-")), name))
        assertFalse(NativeBoundary.isPackaged(File(example), "other.so"))
    }

    @Test fun malformedPathsAreRejectedWithoutLoadingAnyLibrary() {
        for (bad in listOf("../file", "/bad\u0000path", "/folder/../secret", "/./file", "/" + "a".repeat(4096))) {
            assertThrows(IllegalArgumentException::class.java) { NativeBoundary.requireAbsolute(bad) }
        }
    }
}
