// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import org.junit.Assert.*
import org.junit.Test

class PackageSearchTest {
    private fun row(name: String, description: String = "") =
        GuestPackage(name, null, "1", "arm64", "stable", description = description)

    private val fish = row("fish", "friendly interactive shell").copy(installed = "0", updateAvailable = true, installedBytes = 20)
    private val docs = row("fish-doc", "documentation").copy(installed = "1", installedBytes = 80)
    private val other = row("catfish")

    private fun assertOrder(
        input: List<GuestPackage>, query: String, expected: List<GuestPackage>,
        filter: String = "All", sort: String = "Relevance",
    ) {
        for (seed in 0..3) {
            val shuffled = input.shuffled(kotlin.random.Random(seed))
            val snapshot = shuffled.toList()
            assertEquals("$query / $filter / $sort / seed $seed", expected, PackageSearch.results(shuffled, query, filter, sort))
            assertEquals(snapshot, shuffled)
        }
    }

    @Test fun relevanceIsGlobalBeforeTheFirstPageIsTaken() {
        val incidental = (1..250).map { row("aaa-$it", "contains fish integration") }
        val input = incidental + listOf(other, docs, fish, row("bash"))
        assertOrder(input, " FISH ", listOf(fish, docs, other) + incidental.sortedBy { it.name })
        assertEquals(fish, PackageSearch.results(input, "fish").take(100).first())
    }

    @Test fun multiTermQueriesRequireEveryTermButNotThePhrase() {
        val input = listOf(fish, docs, other)
        for (query in listOf("fish shell", "  shell   fish ", "fish\tshell\nfish")) {
            assertOrder(input, query, listOf(fish))
        }
        assertOrder(input, "not-a-package", emptyList())
    }

    @Test fun statusAndSortCanOverrideTheDefaultRanking() {
        val input = listOf(fish, docs, other)
        assertOrder(input, "fish", listOf(fish, docs), filter = "Installed")
        assertOrder(input, "fish", listOf(fish), filter = "Updates")
        assertOrder(input, "fish", listOf(docs, fish, other), sort = "ZA")
        assertOrder(input, "fish", listOf(other, fish, docs), sort = "AZ")
        assertOrder(input, "", listOf(docs, fish, other), sort = "Size")
        assertOrder(input, "fish", listOf(docs, fish), filter = "Installed", sort = "Size")
    }

    @Test fun architectureResolvesTiesEvenForBlankSearchAndExplicitSorts() {
        val portable = fish.copy(architecture = "all")
        val zsh = row("zsh")
        val input = listOf(fish, zsh, portable)
        assertOrder(input, "  ", listOf(portable, fish, zsh))
        for (order in listOf("Relevance", "AZ", "ZA", "Size")) {
            assertOrder(input, "fish", listOf(portable, fish), sort = order)
        }
    }

    @Test fun exactPrefixAllNameMixedAndDescriptionBucketsSurviveFiltering() {
        val expected = listOf(
            row("fish shell"), row("fish shell-doc"), row("a-shell-fish"),
            row("a-fish", "shell"), row("aaa", "fish shell"),
        ).map { it.copy(installed = "1") }
        assertOrder(expected + row("fish shell"), "FISH shell", expected, filter = "Installed")
    }
}
