// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

/** Score each match once; never rescan descriptions or terms inside the sort comparator. */
object PackageSearch {
    private val words = Regex("\\s+")
    private val alphabetical = compareBy<GuestPackage> { it.name }.thenBy { it.architecture }
    private val descending = compareByDescending<GuestPackage> { it.name }.thenBy { it.architecture }
    private val bySize = compareByDescending<GuestPackage> { it.installedBytes ?: -1L }.then(alphabetical)

    fun results(packages: List<GuestPackage>, query: String, filter: String = "All", sort: String = "Relevance"): List<GuestPackage> {
        val text = query.trim()
        val terms = if (text.isEmpty()) emptyList() else text.split(words).distinct()
        val order = when (sort) {
            "ZA" -> descending
            "Size" -> bySize
            "AZ" -> alphabetical
            else -> null
        }
        val ranked = order == null && terms.isNotEmpty()
        val buckets = List(if (ranked) 5 else 1) { ArrayList<GuestPackage>() }
        rows@ for (row in packages) {
            if (filter == "Installed" && row.installed == null || filter == "Updates" && !row.updateAvailable) continue
            if (ranked && row.name.startsWith(text, ignoreCase = true)) {
                buckets[if (row.name.length == text.length) 0 else 1].add(row)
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
