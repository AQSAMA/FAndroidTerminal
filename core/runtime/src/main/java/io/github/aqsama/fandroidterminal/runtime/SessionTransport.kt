// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime

/** One reader and one ordered writer, independent of VT emulation and Compose. */
interface SessionTransport : AutoCloseable {
    /** Reads raw bytes; -1 is EOF, which need not coincide with process exit. */
    suspend fun read(buffer: ByteArray): Int
    /** Completes only after the whole batch has been handed to the transport. */
    suspend fun write(bytes: ByteArray)
    fun resize(rows: Int, columns: Int, widthPixels: Int = 0, heightPixels: Int = 0)
    suspend fun awaitExit(): Int

    /**
     * Called after close. Transports owning a local child must await its reap even if an
     * earlier exit observer was cancelled. Synchronous/provider close needs no second wait.
     */
    suspend fun awaitClosed() {}

    override fun close()
}

/** Explicit argv (including argv[0]) and a replacement environment, never a shell command string. */
data class ShellSpec(
    val executable: String,
    val arguments: List<String>,
    val cwd: String,
    val environment: Map<String, String>,
    val cleanupOnHangup: Boolean = false,
) {
    init {
        require(executable.isNotEmpty() && '\u0000' !in executable) { "Invalid executable" }
        require(cwd.isNotEmpty() && '\u0000' !in cwd) { "Invalid working directory" }
        require(arguments.isNotEmpty() && arguments.none { '\u0000' in it }) { "Invalid argument vector" }
        require(environment.all { (name, value) ->
            name.isNotEmpty() && '=' !in name && '\u0000' !in name && '\u0000' !in value
        }) { "Invalid process environment" }
    }

    internal fun environmentVector(): Array<String> =
        environment.map { (name, value) -> "$name=$value" }.toTypedArray()
}
