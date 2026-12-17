// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.terminal

import java.util.Collections

/** Resolve saved terminal settings without allowing picker order or a duplicate ID to change meaning. */
internal class TerminalChoices<T : Any>(defaultId: String, choices: List<T>, id: (T) -> String) {
    private val byId = buildMap<String, T> {
        for (choice in choices) {
            val key = id(choice)
            require(key.isNotBlank() && key !in this) { "Invalid terminal choice: $key" }
            put(key, choice)
        }
    }
    val default: T = requireNotNull(byId[defaultId]) { "Missing fallback: $defaultId" }
    val all: List<T> = Collections.unmodifiableList(byId.values.toList())

    fun resolve(id: String?): T = byId[id] ?: default
}
