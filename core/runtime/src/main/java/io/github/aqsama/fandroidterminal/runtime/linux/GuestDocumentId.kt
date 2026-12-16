// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

/** Canonical, environment-bound document ancestry shared by SAF queries and grants. */
data class GuestDocumentId(val environment: String, val path: String) {
    val id get() = "$environment:$path"

    fun ancestry(parent: GuestDocumentId? = null): List<String> {
        val anchor = parent?.path ?: "/"
        require((parent == null || parent.environment == environment) &&
            (anchor == "/" || path == anchor || path.startsWith("$anchor/"))) {
            "Document is outside the selected folder"
        }
        val result = mutableListOf("$environment:$anchor")
        if (anchor == path) return result
        var cursor = if (anchor == "/") 1 else anchor.length + 1
        while (cursor < path.length) {
            val end = path.indexOf('/', cursor).let { if (it < 0) path.length else it }
            result.add("$environment:" + path.substring(0, end))
            cursor = end + 1
        }
        return result
    }

    companion object {
        private val validEnvironment = Regex("[a-zA-Z0-9-]+")
        fun parse(value: String): GuestDocumentId {
            val delimiter = value.indexOf(':')
            require(delimiter > 0)
            val environment = value.substring(0, delimiter)
            val raw = value.substring(delimiter + 1)
            require(validEnvironment.matches(environment) && raw.startsWith('/') && raw.length <= 4096 && raw.none(Char::isISOControl))
            val canonical = StringBuilder()
            for (part in raw.splitToSequence('/')) {
                if (part.isEmpty()) continue
                require(part != "." && part != "..")
                canonical.append('/').append(part)
            }
            return GuestDocumentId(environment, if (canonical.isEmpty()) "/" else canonical.toString())
        }
    }
}
