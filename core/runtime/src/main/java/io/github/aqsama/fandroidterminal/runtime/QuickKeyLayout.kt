// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime

/** Physical key order is always left to right. A key belongs to at most one row. */
data class QuickKeyLayout(val always: List<String>, val expanded: List<String>) {
    val size get() = always.size + expanded.size
    val tokens get() = always + SEPARATOR + expanded
    val available get() = supported.filterNot { it in always || it in expanded }

    init {
        require(size <= LIMIT)
        val keys = always + expanded
        require(keys.all { it in supported } && keys.toSet().size == size)
    }

    fun encode() = tokens.joinToString(" ")

    fun row(index: Int): List<String> = when (index) {
        0 -> always
        1 -> expanded
        else -> throw IllegalArgumentException("Unknown quick-key row")
    }

    fun rowOf(name: String): Int? = when (name) {
        in always -> 0
        in expanded -> 1
        else -> null
    }

    fun remove(name: String): QuickKeyLayout = when (rowOf(name)) {
        0 -> copy(always = always - name)
        1 -> copy(expanded = expanded - name)
        else -> this
    }

    /** Add or move before an anchor. Remove first so a move at capacity never overflows. */
    fun move(name: String, row: Int, before: String? = null): QuickKeyLayout {
        require(name in supported && row in 0..1)
        if (before == name && rowOf(name) == row) return this
        val remaining = remove(name)
        require(remaining.size < LIMIT)
        val target = remaining.row(row).toMutableList()
        val insertion = before?.let(target::indexOf)?.takeIf { it >= 0 } ?: target.size
        target.add(insertion, name)
        return if (row == 0) remaining.copy(always = target) else remaining.copy(expanded = target)
    }

    /** Same operation used by move buttons and accessibility actions, including the last position. */
    fun shift(name: String, delta: Int): QuickKeyLayout {
        require(delta == -1 || delta == 1)
        val index = rowOf(name) ?: return this
        val keys = row(index)
        val next = keys.indexOf(name) + delta
        if (next !in keys.indices) return this
        val before = if (delta < 0) keys[next] else keys.getOrNull(next + 1)
        return move(name, index, before)
    }

    companion object {
        const val LIMIT = 16
        const val DEFAULT = "Esc Tab Ctrl Left Up Down Right :: Alt / - Home End PgUp PgDn"
        const val TERMUX = "Esc / - Home Up End PgUp :: Tab Ctrl Alt Left Down Right PgDn"
        const val SEPARATOR = "::" // The pipe is a real key.
        val supported = setOf("Esc", "Ctrl", "Alt", "Tab", "Up", "Down", "Left", "Right",
            "Home", "End", "PgUp", "PgDn", "Insert", "Delete", "/", "-", "|", "~")

        /** Accept older one-row backups. Check the encoded limit before removing duplicates;
         * preserve the first occurrence and never promote an expanded key into an empty row.
         */
        fun parse(value: String): QuickKeyLayout {
            val keys = ArrayList<String>(LIMIT)
            var split: Int? = null
            for (token in value.splitToSequence(' ')) {
                when {
                    token.isBlank() -> continue
                    token == SEPARATOR -> {
                        require(split == null)
                        split = keys.size
                    }
                    else -> {
                        require(token in supported && keys.size < LIMIT)
                        keys.add(token)
                    }
                }
            }
            val boundary = split ?: if (keys.take(3).toSet() == setOf("Esc", "Ctrl", "Alt")) 3 else minOf(7, keys.size)
            val first = keys.take(boundary).distinct()
            val second = keys.drop(boundary).distinct().filterNot { it in first }
            return QuickKeyLayout(first, second)
        }
    }
}
