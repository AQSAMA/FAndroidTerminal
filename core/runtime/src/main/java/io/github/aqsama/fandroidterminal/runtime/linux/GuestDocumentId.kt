// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

/** Canonical, environment-bound document ancestry shared by SAF queries and grants. */
data class GuestDocumentId(val environment: String, val path: String) {
    init {
        // The provider also constructs IDs directly while listing. A copy must obey the
        // same component rules as an ID from the picker before either can confer ancestry.
        require(environment.length in 1..MAX_ENVIRONMENT && validEnvironment.matches(environment)) {
            "Invalid document environment"
        }
        require(path.length in 1..MAX_PATH && path[0] == '/' && path.none(Char::isISOControl) &&
            (path == "/" || !path.endsWith('/') && "//" !in path) && !dotSegment.containsMatchIn(path)) {
            "Invalid guest document path"
        }
    }

    val id = "$environment:$path"

    fun ancestry(parent: GuestDocumentId? = null): List<String> {
        val anchor = parent?.path ?: "/"
        require((parent == null || parent.environment == environment) &&
            (anchor == "/" || path == anchor || path.startsWith("$anchor/"))) {
            "Document is outside the selected folder"
        }
        if (anchor == path) return listOf(id)
        return buildList {
            val first = parent?.id ?: "$environment:/"
            add(first)
            var slash = id.indexOf('/', first.length + 1)
            while (slash >= 0) {
                add(id.substring(0, slash))
                slash = id.indexOf('/', slash + 1)
            }
            add(id)
        }
    }

    companion object {
        // Instance directories use UUIDs. Bound the prefix too: ancestry repeats it per entry.
        private const val MAX_ENVIRONMENT = 36
        private const val MAX_PATH = 4096
        private val validEnvironment = Regex("[a-zA-Z0-9-]+")
        private val dotSegment = Regex("""/\.\.?(?:/|\z)""")
        private val repeatedSlash = Regex("/{2,}")

        fun parse(value: String): GuestDocumentId {
            val delimiter = value.indexOf(':')
            require(delimiter in 1..MAX_ENVIRONMENT && value.length - delimiter - 1 in 1..MAX_PATH)
            val raw = value.substring(delimiter + 1)
            val trimmed = raw.trimEnd('/').ifEmpty { "/" }
            val canonical = if ("//" in trimmed) repeatedSlash.replace(trimmed, "/") else trimmed
            return GuestDocumentId(value.substring(0, delimiter), canonical)
        }
    }
}
