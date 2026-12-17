// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import io.github.aqsama.fandroidterminal.runtime.ShellSpec
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** Original launcher informed by Horus/Rikkahub/Kelivo. No Termux prefix or shell wrapper. */
object LinuxLaunch {
    private val mounts = listOf("system", "apex", "vendor", "android", "android/system")
    private val bindings = listOf(
        "/system:/system", "/apex:/apex", "/vendor:/vendor", "/system:/android/system",
        "/dev", "/proc", "/sys", "/dev/urandom:/dev/random",
    )
    // Bind targets do not refer to the same files that our private-root
    // browser sees. Reserve /shared even when sharing is temporarily off:
    // a task may be restored after the next settings change.
    private val aliases = bindings.map { it.substringAfterLast(':') }.toSet() + "/shared"

    fun privateFolder(path: String): Boolean {
        if (!path.startsWith('/') || path.toByteArray().size >= 4096) return false
        if (path != "/" && path.drop(1).split('/').any { it.isEmpty() || it == "." || it == ".." }) return false
        return aliases.none { path == it || path.startsWith("$it/") }
    }

    fun checkProject(tree: GuestFiles, folder: String) {
        // Do not trust a previously displayed path: the root may have been
        // restored or the folder replaced with a symlink before confirmation.
        check(privateFolder(folder) && tree.canonicalPath(folder) == folder &&
            Files.isDirectory(tree.resolve(folder), NOFOLLOW_LINKS)) {
            "Choose an existing private Linux directory without links or system mounts."
        }
    }

    private val guestDefaults = listOf(
        "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
        "LANG=C.UTF-8", "LC_ALL=C.UTF-8", "TERM=xterm-256color", "COLORTERM=truecolor", "TMPDIR=/tmp",
    )

    fun prepareIntegration(root: File, shared: Boolean) {
        check(Files.isDirectory(root.toPath(), NOFOLLOW_LINKS)) { "Environment root must be a real directory" }
        // Parent first: never inspect android/system through an unverified android link.
        val targets = if (shared) mounts + "shared" else mounts
        for (path in targets) {
            val target = root.toPath().resolve(path)
            check(Files.notExists(target, NOFOLLOW_LINKS) || Files.isDirectory(target, NOFOLLOW_LINKS)) {
                "Integration mount target must be a directory, not a link: $path"
            }
        }
        for (path in targets) {
            val target = root.toPath().resolve(path)
            if (Files.notExists(target, NOFOLLOW_LINKS)) Files.createDirectory(target)
            check(Files.isDirectory(target, NOFOLLOW_LINKS)) { "Invalid integration mount target: $path" }
        }
    }

    fun specification(
        nativeDir: File,
        root: File,
        temporary: File,
        environment: LinuxEnvironment,
        command: List<String> = listOf(environment.shell, "-l"),
        shared: File? = null,
    ): ShellSpec {
        val variables = environment.checkedVariables()
        require(command.isNotEmpty() && command.first().isNotEmpty() && command.none { '\u0000' in it }) {
            "Invalid guest command"
        }
        val proot = nativeDir.resolve("libproot.so")
        val loader = nativeDir.resolve("libproot_loader.so")
        check(proot.isFile && proot.canExecute() && loader.isFile && loader.canExecute()) {
            "Packaged ARM64 runtime is unavailable. Install the ARM64 APK."
        }
        val tmp = temporary.toPath()
        check(Files.notExists(tmp, NOFOLLOW_LINKS) || Files.isDirectory(tmp, NOFOLLOW_LINKS)) {
            "Runtime temporary directory cannot be a link or file"
        }
        prepareIntegration(root, shared != null)
        if (Files.notExists(tmp, NOFOLLOW_LINKS)) Files.createDirectories(tmp)
        check(Files.isDirectory(tmp, NOFOLLOW_LINKS))
        val argv = buildList {
            add(proot.path)
            add("--root-id")
            add("--link2symlink")
            add("--kill-on-exit")
            add("-r"); add(root.path)
            add("-w"); add(environment.startDirectory)
            for (bind in bindings) { add("-b"); add(bind) }
            if (shared != null) { add("-b"); add("${shared.path}:/shared") }

            add("/usr/bin/env"); add("-i")
            add("HOME=/root")
            add("USER=root")
            add("LOGNAME=root")
            add("SHELL=${environment.shell}")
            addAll(guestDefaults)
            addAll(variables)
            addAll(command)
        }
        // Host loader variables must never be combined with the guest variable list.
        val host = buildMap {
            put("PROOT_LOADER", loader.path)
            put("PROOT_TMP_DIR", temporary.path)
            put("TMPDIR", temporary.path)
            put("PATH", "/system/bin")
            put("ANDROID_ROOT", "/system")
            put("ANDROID_DATA", "/data")
            if (environment.compatibility) put("PROOT_NO_SECCOMP", "1")
        }
        return ShellSpec(proot.path, argv, requireNotNull(root.parentFile).path, host)
    }
}
