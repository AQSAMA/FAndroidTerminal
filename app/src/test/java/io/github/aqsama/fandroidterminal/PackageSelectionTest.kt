// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.linux.GuestPackage
import org.junit.Assert.*
import org.junit.Test
import kotlin.system.measureNanoTime

class PackageSelectionTest {
    @Test fun scopedNameAndArchitectureNeverFallBackToAnotherGuest() {
        val a = GuestPackage("curl", "1", "2", "arm64", "one")
        val b = a.copy(architecture = "amd64")
        val c = a.copy(repository = "two")
        val requests = listOf("a|curl:amd64", "a|curl", "a|curl:armhf", "b|curl", "missing|curl")
        val calls = mutableListOf<String>()
        val found = selectedRows(requests) { id ->
            calls.add(id)
            when (id) { "a" -> listOf(a, b); "b" -> listOf(c); else -> emptyList() }
        }
        assertEquals(mapOf("a|curl:amd64" to b, "a|curl" to a, "b|curl" to c), found)
        assertEquals(listOf("a", "b", "missing"), calls)
        assertEquals(emptyMap<String, GuestPackage>(), selectedRows(emptyList()) { error("No catalog needed") })
    }

    /** Standalone opt-in JVM comparison. Never use wall-clock thresholds as correctness tests. */
    companion object {
        @JvmStatic fun main(args: Array<String>) {
            val packages = List(70_000) { i -> GuestPackage("pkg-$i", "1", "2", "arm64", "sample", i % 3 == 0) }
            for (n in listOf(1, 10, 100)) {
                val keys = List(n) { i -> "guest|pkg-" + ((i * 41_369 + 33_115) % packages.size) + ":arm64" }
                // Baseline: two independent eligibility passes in PackageScreen on 000253b.
                fun baseline(): List<List<String>> = listOf("Upgrade", "Remove").map { operation ->
                    keys.filter { key ->
                        val name = key.substringAfter('|')
                        packages.any { row ->
                            row.name == name.substringBefore(':') && (':' !in name || row.architecture == name.substringAfter(':')) &&
                                row.installed != null && (operation != "Upgrade" || row.updateAvailable)
                        }
                    }
                }
                fun candidate(): List<List<String>> {
                    val resolved = selectedRows(keys) { packages }
                    return listOf("Upgrade", "Remove").map { operation ->
                        keys.filter { key -> resolved[key]?.let { it.installed != null && (operation != "Upgrade" || it.updateAvailable) } == true }
                    }
                }
                val expected = baseline()
                val before = mutableListOf<Long>()
                val after = mutableListOf<Long>()
                repeat(15) { i ->
                    fun old() = measureNanoTime { check(baseline() == expected) }
                    fun new() = measureNanoTime { check(candidate() == expected) }
                    val pair = if (i % 2 == 0) old() to new() else new() to old()
                    if (i >= 6) {
                        before.add(if (i % 2 == 0) pair.first else pair.second)
                        after.add(if (i % 2 == 0) pair.second else pair.first)
                    }
                }
                val old = before.sorted()[4] / 1e6
                val fresh = after.sorted()[4] / 1e6
                println("rows=70000 selected=$n before_ms=$old after_ms=$fresh ratio=" + old / fresh)
            }
        }
    }
}
