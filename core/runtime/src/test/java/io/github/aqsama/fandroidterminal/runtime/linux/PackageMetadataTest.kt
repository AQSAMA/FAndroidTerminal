// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import io.github.aqsama.fandroidterminal.runtime.ShellSpec
import java.io.IOException
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class PackageMetadataTest {
    private val git = GuestPackage("git", "1.0", "2.0", "arm64", "stable")

    @Test fun aptJoinsOnNameAndArchitectureKeepingAvailableAndLocalOnlyRows() {
        val rows = PackageMetadata.apt(
            available = """
                Listing...
                bash/stable 5.3 arm64 [upgradable from: 5.2]
                git/stable 2.0 arm64
                git/stable 2.0 amd64
                libfoo/stable 2.0 all
                broken/stable 2.0
            """.trimIndent(),
            installed = """
                Listing...
                bash/now 5.2 arm64 [installed]
                git/now 1.0 arm64 [installed]
                private/now 1.0 arm64 [installed,local]
            """.trimIndent(),
            descriptions = "git - fast - distributed version control\nprivate:arm64 - Private package\nmalformed\n",
            sizes = "git\tarm64\t123\ngit\tamd64\t456\n",
        )
        val described = git.copy(description = "fast - distributed version control")
        val expected = listOf(
            GuestPackage("bash", "5.2", "5.3", "arm64", "stable", updateAvailable = true),
            described.copy(installedBytes = 123L * 1024), described.copy(architecture = "amd64", installed = null),
            GuestPackage("libfoo", null, "2.0", "all", "stable"),
            GuestPackage("private", "1.0", null, "arm64", "now", description = "Private package"),
        )
        assertEquals(expected, rows)
    }

    @Test fun aptSizesNeverOverflowOrBorrowAnUninstalledArchitecturesSize() {
        val max = Long.MAX_VALUE / 1024
        for ((raw, expected) in mapOf("0" to 0L, max.toString() to max * 1024,
            (max + 1).toString() to null, "-1" to null, "unknown" to null)) {
            val row = PackageMetadata.apt("", "git/now 1.0 arm64", sizes = "git\tarm64\t$raw").single()
            assertEquals(raw, expected, row.installedBytes)
        }
    }

    @Test fun controlParagraphsMatchAllIdentityFieldsAndHandleBothLineEndings() {
        fun record(name: String, version: String, arch: String) =
            "Package: $name\nVersion: $version\nArchitecture: $arch\n"
        val unrelated = listOf(record("git", "9.0", "arm64"), record("git", "2.0", "amd64"), record("other", "2.0", "arm64"))
        val match = record("git", "2.0", "arm64") +
            "Installed-Size: 42\nSize: 1024\nDescription: Version control\n More information\n .\n Another paragraph"
        val control = (unrelated.map { it + "Size: 99" } + match).joinToString("\n\n")
        val expected = git.copy(downloadBytes = 1024, candidateInstalledBytes = 42L * 1024,
            description = "Version control\nMore information\n\nAnother paragraph")
        for (text in listOf(control, control.replace("\n", "\r\n"))) {
            assertEquals(expected, PackageMetadata.aptDetails(git, text))
            val missing = git.copy(architecture = "all")
            assertEquals(missing, PackageMetadata.aptDetails(missing, text))
        }
    }

    @Test fun apkPreservesHyphenatedNamesDescriptionsUpdatesAndInstalledDatabaseBytes() {
        val rows = PackageMetadata.apk(
            available = "python3-dev-3.12.9-r0 - headers\nlibfoo-2-1.0-r2 - Development headers - extra\ngit-2.0-r0 - source control\n",
            installed = "python3-dev-3.12.8-r0\nlocal-tool-1.0-r0\ngit-2.0-r0\n",
            architecture = "aarch64\n",
            updates = "python3-dev-3.12.8-r0 < 3.12.9-r0",
            metadata = "P:git\nV:2.0-r0\nI:2048\nT:source control\n\nP:local-tool\nV:1.0-r0\nI:512\nT:Private tool\n",
        )
        val repo = "Configured apk repositories"
        val expected = listOf(
            GuestPackage("python3-dev", "3.12.8-r0", "3.12.9-r0", "aarch64", repo, true, "headers"),
            GuestPackage("libfoo-2", null, "1.0-r2", "aarch64", repo, description = "Development headers - extra"),
            GuestPackage("local-tool", "1.0-r0", null, "aarch64", repo, description = "Private tool", installedBytes = 512),
            GuestPackage("git", "2.0-r0", "2.0-r0", "aarch64", repo, description = "source control", installedBytes = 2048),
        )
        assertEquals(expected.sortedBy { it.name }, rows.sortedBy { it.name })
    }

    @Test fun typedAndCopiedSelectionsShareValidationAndCountDistinctNames() {
        assertEquals(listOf("git", "curl", "zsh"), PackageMetadata.names("git, curl\nzsh git"))
        val copied = "git:arm64\t1.0 → 2.0\tarm64\tDebian\ncurl\t— → 3.0\tAlpine"
        assertEquals(listOf("git:arm64", "curl"), PackageMetadata.importNames(copied))
        val full = List(100) { "pkg$it" }
        val longest = "x".repeat(180)
        for (parse in listOf(PackageMetadata::names, PackageMetadata::importNames)) {
            assertEquals(full, parse((full + full).joinToString("\n")))
            assertEquals(listOf(longest), parse(longest))
            for (bad in listOf("--allow-untrusted", "git;id", "$(id)", "../git", "git=99", "pkg:", longest + "x",
                (full + "pkg100").joinToString("\n"))) {
                assertThrows(bad, IllegalArgumentException::class.java) { parse(bad) }
            }
        }
    }

    private fun shell(command: String) =
        ShellSpec("/bin/sh", listOf("/bin/sh", "-c", command), "/tmp", mapOf("PATH" to "/usr/bin:/bin"))

    @Test fun commandsReportExitStatusMergedOutputAndClosedStdin() {
        val cases = mapOf(
            "printf structured; exit 17" to GuestCommand.Result(17, "structured"),
            "if read value; then exit 1; else printf eof; fi" to GuestCommand.Result(0, "eof"),
            "printf first; printf second >&2" to GuestCommand.Result(0, "firstsecond"),
        )
        for ((script, expected) in cases) assertEquals(script, expected, GuestCommand.run(shell(script), {}))
    }

    @Test(timeout = 5000) fun cancellationIsPropagatedBeforeAndAfterProcessStart() {
        val missing = ShellSpec("/not/executable", listOf("/not/executable"), "/tmp", emptyMap())
        val before = CancellationException("cancelled before startup")
        assertSame(before, assertThrows(CancellationException::class.java) { GuestCommand.run(missing, { throw before }) })
        var checks = 0
        val running = CancellationException("cancel")
        assertSame(running, assertThrows(CancellationException::class.java) {
            GuestCommand.run(shell("exec sleep 30"), { if (++checks > 1) throw running })
        })
    }

    @Test(timeout = 5000) fun readerFailureStopsCaptureAndRetainsTheCause() {
        val stopped = IOException("consumer stopped")
        val failure = assertThrows(IllegalStateException::class.java) {
            GuestCommand.run(shell("printf package; exec sleep 30"), {}, { throw stopped })
        }
        assertSame(stopped, failure.cause)
        assertEquals(stopped.message, failure.message)
    }
}
