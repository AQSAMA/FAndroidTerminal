// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

/** Score each match once; never rescan descriptions or terms inside the sort comparator. */
object PackageSearch {
    private val words = Regex("\\s+")
    private val alphabetical = compareBy<GuestPackage> { it.name }.thenBy { it.architecture }
    private val descending = compareByDescending<GuestPackage> { it.name }.thenBy { it.architecture }
    private val bySize = Comparator<GuestPackage> { a, b ->
        val size = (b.installedBytes ?: -1L).compareTo(a.installedBytes ?: -1L)
        if (size == 0) alphabetical.compare(a, b) else size
    }

    fun results(packages: List<GuestPackage>, query: String, filter: String = "All", sort: String = "Relevance"): List<GuestPackage> {
        if (packages.isEmpty()) return emptyList()
        val text = query.trim()
        // A single word needs no token list or per-package iterator. Keep the original
        // phrase for exact/prefix ranking even when several terms are identical.
        val terms = if (words.containsMatchIn(text)) text.split(words).distinct() else emptyList()
        val order = when (sort) {
            "ZA" -> descending
            "Size" -> bySize
            "AZ" -> alphabetical
            else -> null
        }
        val ranked = order == null && text.isNotEmpty()
        val installed = filter == "Installed"
        val updates = filter == "Updates"
        val buckets = List(if (ranked) 5 else 1) { ArrayList<GuestPackage>() }
        rows@ for (row in packages) {
            if (installed && row.installed == null || updates && !row.updateAvailable) continue
            if (text.isEmpty()) {
                buckets[0].add(row)
                continue
            }
            if (ranked && row.name.startsWith(text, ignoreCase = true)) {
                buckets[if (row.name.length == text.length) 0 else 1].add(row)
                continue
            }
            if (terms.isEmpty()) {
                // For relevance, position zero was already checked by the prefix match.
                val inName = row.name.indexOf(text, if (ranked) 1 else 0, ignoreCase = true) >= 0
                if (!inName && !row.description.contains(text, ignoreCase = true)) continue
                buckets[if (!ranked) 0 else if (inName) 2 else 4].add(row)
                continue
            }
            var nameHits = 0
            for (term in terms) {
                if (row.name.contains(term, ignoreCase = true)) nameHits++
                else if (!row.description.contains(term, ignoreCase = true)) continue@rows
            }
            val bucket = when {
                !ranked -> 0
                nameHits == 0 -> 4
                nameHits == terms.size -> 2
                else -> 3
            }
            buckets[bucket].add(row)
        }
        for (bucket in buckets) bucket.sortWith(order ?: alphabetical)
        if (!ranked) return buckets.single()
        val first = buckets.firstOrNull { it.isNotEmpty() } ?: return emptyList()
        for (bucket in buckets) if (bucket !== first && bucket.isNotEmpty()) first.addAll(bucket)
        return first
    }
}
