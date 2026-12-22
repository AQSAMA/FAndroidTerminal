// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** Reject malformed paths before the existing provider ABI sees them. Never load from shared storage. */
internal object NativeBoundary {
    private val application = Regex("""io\.github\.aqsama\.fandroidterminal(?:\.(?:debug|preview))?-[^/]+""")
    fun requireAbsolute(path: String) {
        require(path.startsWith('/') && path.length < 4096 && path.none(Char::isISOControl) &&
            path.split('/').none { it == "." || it == ".." }) { "Invalid provider path" }
    }

    fun isPackaged(path: File, name: String): Boolean {
        val location = path.parentFile?.parentFile ?: return false
        val installation = location.parentFile ?: return false
        val store = installation.path
        return path.isAbsolute && path.name == name && path.parentFile?.name in setOf("arm64", "x86_64") &&
            location.name == "lib" && application.matches(installation.name) &&
            (store.startsWith("/data/app/") || Regex("""/mnt/expand/[^/]+/app/.+""").matches(store))
    }

    fun checkLibrary(path: String, name: String) {
        requireAbsolute(path)
        val library = File(path)
        require(isPackaged(library, name) && library.canonicalFile == library &&
            Files.isRegularFile(library.toPath(), LinkOption.NOFOLLOW_LINKS)) { "Not a packaged runtime library" }
    }
}
