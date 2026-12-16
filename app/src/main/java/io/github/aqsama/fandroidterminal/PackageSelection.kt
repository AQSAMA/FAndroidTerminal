// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.linux.GuestPackage

/**
 * Resolve only requested names. Walk each selected environment at most once; keep memory
 * proportional to the review (100), not the package count (often 70,000+). A qualified
 * selection must never silently resolve to another architecture.
 */
internal fun selectedRows(
    keys: Collection<String>,
    catalog: (String) -> List<GuestPackage>,
): Map<String, GuestPackage> {
    if (keys.isEmpty()) return emptyMap()
    val result = HashMap<String, GuestPackage>(keys.size)
    for ((id, group) in keys.groupBy { it.substringBefore('|') }) {
        val wanted = group.groupBy { it.substringAfter('|').substringBefore(':') }.toMutableMap()
        for (row in catalog(id)) {
            val matches = wanted[row.name] ?: continue
            for (key in matches) {
                if (':' !in key || key.substringAfter(':') == row.architecture) result.putIfAbsent(key, row)
            }
            if (matches.all { it in result }) wanted.remove(row.name)
            if (wanted.isEmpty()) break
        }
    }
    return result
}
