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

/**
 * Snapshot process inputs before validating them. A reviewed job may leave the main
 * thread for file preparation and return later; callers never retain a mutable
 * handle to this vector. argv[0] may be an alias, and empty positional arguments
 * are valid. Do not print argument or environment values in diagnostics.
 */
class ShellSpec(
    val executable: String,
    arguments: List<String>,
    val cwd: String,
    environment: Map<String, String>,
    val cleanupOnHangup: Boolean = false,
) {
    val arguments: List<String> = java.util.Collections.unmodifiableList(ArrayList(arguments))
    val environment: Map<String, String> = java.util.Collections.unmodifiableMap(LinkedHashMap(environment))

    init {
        validatePath(executable, "executable")
        validatePath(cwd, "working directory")
        require(this.arguments.isNotEmpty() && this.arguments.all { it.verbatim() }) { "Invalid argument vector" }
        for ((name, value) in this.environment) {
            require(name.isNotEmpty() && '=' !in name && name.verbatim() && value.verbatim()) {
                "Invalid process environment"
            }
        }
    }

    private fun validatePath(path: String, kind: String) {
        require(path.isNotEmpty() && path.verbatim()) { "Invalid $kind" }
    }

    // Embedded NUL terminates a native element. Reject malformed UTF-16 instead
    // of letting an encoding replacement silently change a reviewed argument.
    private fun String.verbatim(): Boolean {
        var i = 0
        while (i < length) {
            val c = this[i++]
            if (c == '\u0000' || c.isLowSurrogate()) return false
            if (c.isHighSurrogate() && (i >= length || !this[i++].isLowSurrogate())) return false
        }
        return true
    }

    internal fun environmentVector(): Array<String> {
        val rows = environment.entries.iterator()
        return Array(environment.size) { rows.next().let { it.key + "=" + it.value } }
    }

    fun copy(
        executable: String = this.executable, arguments: List<String> = this.arguments,
        cwd: String = this.cwd, environment: Map<String, String> = this.environment,
        cleanupOnHangup: Boolean = this.cleanupOnHangup,
    ) = ShellSpec(executable, arguments, cwd, environment, cleanupOnHangup)

    override fun equals(other: Any?): Boolean = other is ShellSpec &&
        executable == other.executable && arguments == other.arguments && cwd == other.cwd &&
        environment == other.environment && cleanupOnHangup == other.cleanupOnHangup

    override fun hashCode() = java.util.Objects.hash(executable, arguments, cwd, environment, cleanupOnHangup)
    override fun toString() = "ShellSpec(redacted)"
}
