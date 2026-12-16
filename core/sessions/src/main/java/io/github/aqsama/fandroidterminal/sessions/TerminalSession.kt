// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import io.github.aqsama.fandroidterminal.runtime.ExecutionMode
import io.github.aqsama.fandroidterminal.runtime.SessionTransport
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import org.connectbot.terminal.TerminalDimensions
import org.connectbot.terminal.TerminalEmulator
import org.connectbot.terminal.TerminalEmulatorFactory

sealed interface SessionStatus {
    data object Starting : SessionStatus
    data object Running : SessionStatus
    data class Exited(val code: Int) : SessionStatus
    data class Failed(val message: String) : SessionStatus
}

/** One live emulator per session. A finished terminal remains readable until explicitly removed. */
class TerminalSession internal constructor(
    title: String,
    val environmentId: String? = null,
    val mode: ExecutionMode = if (environmentId == null) ExecutionMode.Android else ExecutionMode.PRoot,
) : AutoCloseable {
    val id = UUID.randomUUID().toString()
    var executionIdentity by mutableStateOf(mode.identity)
    var title by mutableStateOf(title)
    var archived by mutableStateOf(false)
        internal set

    private val closed = AtomicBoolean()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val keyboard = TerminalInput()
    private val sizes = Channel<TerminalDimensions>(Channel.CONFLATED)
    private val state = MutableStateFlow<SessionStatus>(SessionStatus.Starting)
    val status: StateFlow<SessionStatus> = state.asStateFlow()
    private val bells = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val bell: SharedFlow<Unit> = bells.asSharedFlow()
    private var transport: SessionTransport? = null
    private val terminalLock = Any()
    private var outputFinished = false
    private var stopping = false

    val emulator: TerminalEmulator = TerminalEmulatorFactory.create(
        defaultForeground = Color(0xFFE6E1E5),
        defaultBackground = Color(0xFF141218),
        onKeyboardInput = { bytes ->
            if (!closed.get() && !stopping && !keyboard.offer(bytes)) {
                // Never silently discard bytes then execute a later Enter on truncated input.
                fail(IOException("Terminal input exceeded 4 MiB while the process was not reading"))
            }
        },
        onBell = { bells.tryEmit(Unit) },
        autoDetectUrls = true,
        onResize = { sizes.trySend(it) },
        onClipboardCopy = null,
    )

    internal fun start(open: suspend () -> SessionTransport) {
        scope.launch {
            try {
                val opened = withContext(NonCancellable) { open() }
                if (closed.get() || stopping) {
                    opened.close()
                    return@launch
                }
                transport = opened
                // A tab may already have been measured while its process was starting.
                sizes.trySend(emulator.dimensions)
                worker {
                    for (size in sizes) {
                        opened.resize(size.rows.coerceAtLeast(1), size.columns.coerceAtLeast(1),
                            size.widthPixels, size.heightPixels)
                    }
                }
                state.value = SessionStatus.Running
                worker { keyboard.drain(opened::write) }
                val reader = worker { readOutput(opened) }
                val code = opened.awaitExit()
                stopInput()
                // A detached child may retain the slave. Preserve final output but never
                // let a late read append bytes after the exit marker or a tab close.
                withTimeoutOrNull(1_000) { reader.join() }
                reader.cancel()
                disconnect()
                synchronized(terminalLock) {
                    outputFinished = true
                    if (!closed.get() && state.value !is SessionStatus.Failed) {
                        emulator.writeInput("\r\n[Session finished: $code]\r\n".toByteArray())
                        state.value = SessionStatus.Exited(code)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                fail(error)
            }
        }
    }

    private fun worker(block: suspend () -> Unit): Job = scope.launch(Dispatchers.IO) {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            withContext(Dispatchers.Main.immediate) { if (!stopping) fail(error) }
        }
    }

    private suspend fun readOutput(opened: SessionTransport) {
        val buffer = ByteArray(16 * 1024)
        while (!closed.get()) {
            val count = opened.read(buffer)
            if (count < 0) return
            if (count == 0) { yield(); continue }
            synchronized(terminalLock) {
                if (closed.get() || outputFinished) return
                emulator.writeInput(buffer, 0, count)
            }
        }
    }

    private fun stopInput() {
        stopping = true
        keyboard.close()
        sizes.cancel()
    }

    private fun disconnect() {
        val owned = transport ?: return
        transport = null
        runCatching { owned.close() }
    }

    private fun fail(error: Exception) {
        if (closed.get() || state.value is SessionStatus.Failed) return
        stopInput()
        disconnect()
        state.value = SessionStatus.Failed(error.message ?: error.javaClass.simpleName)
        scope.cancel()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        stopInput()
        disconnect()
        scope.cancel()
        synchronized(terminalLock) { emulator.close() }
    }
}
