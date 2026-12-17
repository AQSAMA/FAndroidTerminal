// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.content.Context
import io.github.aqsama.fandroidterminal.runtime.AndroidShell
import io.github.aqsama.fandroidterminal.runtime.ShellSpec
import io.github.aqsama.fandroidterminal.runtime.linux.CliLauncher
import io.github.aqsama.fandroidterminal.sessions.TerminalService
import io.github.aqsama.fandroidterminal.sessions.TerminalSession
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Never trim, normalize or repair the text after review. A leading sign can be a sh option. */
internal fun validCell(command: String): Boolean =
    visibleLine(command) && command.first() != '-' && command.first() != '+'

internal fun validCellArgument(value: String): Boolean = value.isEmpty() || visibleLine(value)

private fun visibleLine(value: String): Boolean {
    if (value.length !in 1..4096 || value.toByteArray().size > 4096) return false
    var visible = false
    var index = 0
    while (index < value.length) {
        val point = Character.codePointAt(value, index)
        index += Character.charCount(point)
        when (Character.getType(point).toByte()) {
            Character.CONTROL, Character.FORMAT, Character.SURROGATE,
            Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> return false
            Character.SPACE_SEPARATOR, Character.NON_SPACING_MARK,
            Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> Unit
            else -> visible = true
        }
    }
    return visible
}

/** Transient argv only. In particular, neither the directory nor the value of $1 is shell source. */
internal class NotebookCellCommand(private val command: String, private val argument: String) {
    init {
        require(validCell(command) && validCellArgument(argument)) { "Invalid runbook input" }
    }

    private companion object {
        val secret by lazy {
            javax.crypto.spec.SecretKeySpec(ByteArray(32).also(java.security.SecureRandom()::nextBytes), "HmacSHA256")
        }
    }

    /** Repeated submissions match even after the Activity is removed and recreated.
     * No command, input or deterministic digest needs to outlive the service. */
    fun taskToken(guest: String?, folder: String?): ByteArray {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(secret)
        for (part in listOf(guest.orEmpty(), folder ?: if (guest == null) "" else "/root", command, argument)) {
            val encoded = part.toByteArray()
            mac.update(java.nio.ByteBuffer.allocate(4).putInt(encoded.size).array())
            mac.update(encoded)
        }
        return mac.doFinal()
    }

    private fun argv(shell: String) = listOf(shell, "-c", command, "runbook", argument)

    fun android(home: File, cache: File): ShellSpec {
        val base = AndroidShell.specification(home, cache)
        return base.copy(arguments = argv(base.executable))
    }

    fun linux(guest: String, directory: String?): CliLauncher {
        val path = directory ?: "/root"
        require(visibleLine(path) && path.split('/').none { it == "." || it == ".." }) {
            "Invalid runbook directory"
        }
        return CliLauncher(UUID.randomUUID().toString(), "Runbook", guest, path, argv("/bin/sh")).validated()
    }
}

/** Only after foreground confirmation. Capture the owner's epoch before any dispatcher handoff. */
internal suspend fun runNotebookCell(
    context: Context,
    owner: TerminalService,
    guest: String?,
    directory: String?,
    command: String,
    argument: String = "",
    onCreated: (TerminalSession) -> Unit,
    stillBound: () -> Boolean,
): TerminalSession {
    val admission = SessionAdmission(context, owner, stillBound)
    return withContext(Dispatchers.Main.immediate) {
        // Publish ownership on the same dispatcher before returning to a
        // composition that may already be disappearing during rotation.
        admission.create(SessionLaunch(guest, directory = directory), NotebookCellCommand(command, argument))
            .also(onCreated)
    }
}
