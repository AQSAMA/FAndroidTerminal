// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import org.junit.Assert.*
import org.junit.Test

class CatalogBoundaryTest {
    @Test fun pinMetadataMustFitTheInstallerMarkerAndLaunchSettings() {
        val image = LinuxImages.get("debian")
        for (bad in listOf(
            image.copy(imageId = "a\nb"), image.copy(distribution = "a/b"),
            image.copy(version = "1".repeat(41)), image.copy(shell = "bin/sh"),
            image.copy(shell = "/bin/\tsh"), image.copy(url = "https://broken host/archive.tar.xz"),
        )) assertThrows(IllegalArgumentException::class.java) { bad.verifyPin() }
    }

    @Test fun repeatedWordsDoNotTurnANameMatchIntoAPhraseMatch() {
        fun row(name: String, size: Long?) = GuestPackage(
            name, "1", null, "arm64", "stable", description = "TOOL", installedBytes = size,
        )
        val exact = row("tool", 0)
        val prefix = row("tool-doc", null)
        val infix = row("atool", Long.MAX_VALUE)
        val description = row("doc", 1000)
        val input = listOf(description, exact, infix, prefix)
        assertEquals(listOf(exact, prefix, infix, description), PackageSearch.results(input, " TOOL "))
        assertEquals(listOf(infix, exact, prefix, description), PackageSearch.results(input, "tool tool"))
        assertEquals(listOf(infix, description, exact, prefix), PackageSearch.results(input, "tool", sort = "Size"))
    }
}
