// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

/** Invoked only through su/app_process, never inside the application process. */
object RootChroot {
    @JvmStatic external fun run(root: String, uid: Int, shared: String, directory: String, shell: String, variables: Array<String>): Int
    @JvmStatic fun main(args: Array<String>) {
        if (args.size < 6) kotlin.system.exitProcess(125)
        val (library, root, owner, shared, directory) = args
        val uid = owner.toIntOrNull()?.takeIf { it > 0 } ?: kotlin.system.exitProcess(125)
        val shell = args[5]
        val variables = args.copyOfRange(6, args.size)
        try {
            NativeBoundary.checkLibrary(library, "libchroot.so")
            NativeBoundary.requireAbsolute(root)
            require(java.io.File(root).name == "rootfs")
            if (shared.isNotEmpty()) NativeBoundary.requireAbsolute(shared)
            if (directory != "!repair") NativeBoundary.requireAbsolute(directory)
            NativeBoundary.requireAbsolute(shell)
            require(variables.all { it.indexOf('=') > 0 && '\u0000' !in it })
        } catch (_: Exception) {
            System.err.println("Invalid runtime path or environment")
            kotlin.system.exitProcess(125)
        }
        System.load(library)
        kotlin.system.exitProcess(run(root, uid, shared, directory, shell, variables))
    }
}
