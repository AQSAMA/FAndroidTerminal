// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import java.net.URI

/** Terminal output, clipboard text and links are untrusted data, including in confirmation UI. */
internal object InputReview {
    private const val MAX_BYTES = 1_048_576
    enum class Decision { Direct, Confirm, TooLarge, Unsafe }

    private fun hidden(c: Char): Boolean = (c.isISOControl() && c !in "\t\r\n") ||
        c in '\u202a'..'\u202e' || c in '\u2066'..'\u2069'

    fun paste(text: String, confirmLines: Boolean): Decision {
        if (text.length > MAX_BYTES || text.toByteArray().size > MAX_BYTES) return Decision.TooLarge
        if (text.any(::hidden)) return Decision.Unsafe
        if (confirmLines && text.any { it == '\n' || it == '\r' }) return Decision.Confirm
        return Decision.Direct
    }

    fun guestArgument(path: String): String? {
        if (!path.startsWith('/') || path.length >= 4096 || path.any(Char::isISOControl) ||
            path.split('/').drop(1).any { it == "." || it == ".." || it.isEmpty() } ||
            paste(path, true) != Decision.Direct) return null
        return quoteLiveGuestPath(path).takeIf { it.toByteArray().size <= 8192 }
    }

    /** Reject user-info, hidden direction changes, platform schemes and malformed authorities.
     * A browser receives the same parsed ASCII URL whose host the user reviewed. */
    fun link(text: String): URI? {
        if (text.length !in 1..8192 || text.any(::hidden)) return null
        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        return uri.takeIf {
            !it.isOpaque && it.scheme?.lowercase() in setOf("http", "https") &&
                !it.host.isNullOrBlank() && it.userInfo == null && it.port in -1..65535
        }
    }
}
