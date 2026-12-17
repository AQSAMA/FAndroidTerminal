// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.concurrent.CancellationException

/** One resolution rule for launch and displayed startup paths. Run with guest-file admission. */
object EnvironmentStartup {
    fun resolve(
        environment: LinuxEnvironment,
        guest: GuestFiles,
        inheritedShell: String?,
        inheritedDirectory: String?,
        directory: String? = null,
    ): LinuxEnvironment {
        // A valid POSIX filename can still be invalid in a saved LinuxEnvironment.
        val shell = inheritedShell?.takeIf { it.none(Char::isISOControl) && acceptsExecutable(guest, it) }
            ?: environment.shell
        // Explicit requests are checked by their owner, not silently replaced by a preference.
        val start = directory ?: inheritedDirectory?.takeIf { path ->
            path.none(Char::isISOControl) && guest.accepts(path) { Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }
        } ?: environment.startDirectory
        if (shell == environment.shell && start == environment.startDirectory) return environment
        return environment.copy(shell = shell, startDirectory = start)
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
