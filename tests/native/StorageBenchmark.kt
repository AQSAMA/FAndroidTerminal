// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import com.sun.management.ThreadMXBean
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.util.Locale
import java.util.UUID
import kotlin.random.Random

// Run from this repository root using Kotlin/JVM, an OpenJDK 17+ with the HotSpot
// ThreadMXBean allocation extension, and the runtime's existing XZ 1.10 jar.
// A Linux filesystem with POSIX permissions is required. No Android or network.
//
// Set XZ_JAR to the absolute path to the xz-1.10.jar used by core:runtime. Set
// SOURCE to "." or the absolute path to an unmodified baseline worktree.
//
// WORK=$(mktemp -d)
// SOURCE=.
// RUNTIME="$SOURCE/core/runtime/src/main/java/io/github/aqsama/fandroidterminal/runtime"
// FIXTURES="$SOURCE/core/runtime/src/test/java/io/github/aqsama/fandroidterminal/runtime/linux"
// kotlinc -cp "$XZ_JAR" "$RUNTIME"/SessionTransport.kt "$RUNTIME"/linux/*.kt \
//   "$FIXTURES"/TarFixture.kt tests/native/StorageBenchmark.kt -d "$WORK/benchmark.jar"
// kotlin -J-Xmx512m -J-XX:ActiveProcessorCount=2 -cp "$XZ_JAR:$WORK/benchmark.jar" \
//   io.github.aqsama.fandroidterminal.runtime.linux.StorageBenchmarkKt
//
// Compile both versions with identical Kotlin/JDK settings and use the same temp
// filesystem. Repeat in alternating order with no concurrent build. Setup is
// outside measurement, and files/cache pages are warm. APT/search use 3 warmup
// and 7 measured rounds; filesystem cases use 2 warmup and 5 measured rounds.
// Results are medians of per-run samples, not retained heap, system-wide memory,
// cold I/O, Android device performance, or live package-manager execution.
private fun measure(label: String, entries: Int, warmups: Int = 3, samples: Int = 7, block: () -> Unit) {
    val bean = ManagementFactory.getThreadMXBean() as? ThreadMXBean
        ?: error("This JDK does not expose per-thread allocation counts")
    check(bean.isThreadAllocatedMemorySupported)
    bean.isThreadAllocatedMemoryEnabled = true
    repeat(warmups) { block() }
    val wall = LongArray(samples)
    val allocated = LongArray(samples)
    repeat(samples) { index ->
        val beforeBytes = bean.currentThreadAllocatedBytes
        val start = System.nanoTime()
        block()
        wall[index] = System.nanoTime() - start
        allocated[index] = bean.currentThreadAllocatedBytes - beforeBytes
    }
    val medianNs = wall.sorted()[samples / 2]
    val medianBytes = allocated.sorted()[samples / 2]
    println(String.format(Locale.ROOT, "%s: %.2f ms; %.0f entries/s; %d JVM bytes allocated",
        label, medianNs / 1e6, entries * 1e9 / medianNs, medianBytes))
}

fun main() {
    val packages = 32_000
    val available = (1..packages).joinToString("\n") { "libtest$it/stable 23.4-2 arm64 [upgradable from: 23.4-1]" }
    val installed = (1..2_000).joinToString("\n") { "libtest$it/now 23.4-1 arm64 [installed]" }
    val descriptions = (1..packages).joinToString("\n") { "libtest$it - A test library for an arm64 linux distribution" }
    val sizes = (1..2_000).joinToString("\n") { "libtest$it\tarm64\t200" }
    fun readApt() = PackageMetadata.apt(available, installed, descriptions, sizes)
    measure("APT metadata", packages) {
        val rows = readApt()
        check(rows.size == packages && rows.first().installedBytes == 204_800L)
    }
    val rows = readApt().shuffled(Random(7))
    measure("Package relevance", packages) {
        check(PackageSearch.results(rows, "libtest").size == packages)
    }

    val directory = Files.createTempDirectory("fandroid-storage-benchmark").toFile()
    try {
        val files = EnvironmentFiles(directory)
        val environment = LinuxEnvironment(UUID.randomUUID().toString(), "Benchmark", "Ready")
        files.save(environment)
        val root = files.root(environment.id).apply { check(mkdir()) }
        File(root, ".fandroid-ready").writeText("OK")
        val entries = 1_000
        repeat(entries) { File(root, "test$it").writeText("payload number $it") }
        measure("Backup export of $entries small files", entries, warmups = 2, samples = 5) {
            val output = ByteArrayOutputStream()
            EnvironmentBackup(files).export(environment, output)
            check(output.size() > 15_000)
        }

        val archive = File(directory, "fixture.tar.gz")
        archive.writeBytes(TarFixture.buildGzip((1..entries).map {
            TarFixture.Entry.File("usr/bin/file$it", byteArrayOf(42))
        }))
        measure("Tar.gz extraction and cleanup of $entries small files", entries, warmups = 2, samples = 5) {
            val staging = File(directory, "staging").apply { check(mkdir()) }
            check(SafeTarExtractor().extract(archive, staging, ArchiveFormat.TAR_GZ).fileCount == entries)
            EnvironmentFiles.deleteTree(staging)
        }
    } finally {
        EnvironmentFiles.deleteTree(directory)
    }
}
