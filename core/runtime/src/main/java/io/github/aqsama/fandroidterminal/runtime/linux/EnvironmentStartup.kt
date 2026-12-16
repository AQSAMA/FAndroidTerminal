// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.concurrent.CancellationException

/** One resolution rule for launch and displayed startup paths. Run with guest-file admission. */
object EnvironmentStartup {
    fun resolve(environment: LinuxEnvironment, guest: GuestFiles, inheritedShell: String?, inheritedDirectory: String?, directory: String? = null): LinuxEnvironment {
        val shell = inheritedShell?.takeIf { acceptsExecutable(guest, it) }
        val start = directory ?: inheritedDirectory?.takeIf { path ->
            guest.accepts(path) { Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }
        }
        return environment.copy(shell = shell ?: environment.shell, startDirectory = start ?: environment.startDirectory)
    }

    /** Searchable directories are not executables. Resolve links inside the guest root only. */
    fun acceptsExecutable(guest: GuestFiles, path: String): Boolean =
        guest.accepts(path) { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) && Files.isExecutable(it) }

    private inline fun GuestFiles.accepts(path: String, predicate: (Path) -> Boolean): Boolean = try {
        predicate(resolve(path))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: IOException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    } catch (_: IllegalStateException) {
        false
    }
}
