// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import io.github.aqsama.fandroidterminal.runtime.SessionTransport
import kotlinx.coroutines.*

/**
 * The service dispatcher owns one transport and its reaping lease. Input/output work can
 * stop now, but a registered guest stays occupied until pending open and close have settled.
 */
internal class SessionProcess(private val scope: CoroutineScope) {
    private var pending = true
    private var stopping = false
    private var reaping = false
    private var reaped = false
    private var transport: SessionTransport? = null
    private var driver: Job? = null
    private val afterReap = mutableListOf<() -> Unit>()

    fun start(
        open: suspend () -> SessionTransport,
        run: suspend (SessionTransport) -> Unit,
        failed: (Exception) -> Unit,
    ) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                if (stopping) return@launch
                // Once open starts it must either hand us the transport or clean up its own
                // partial child, even if the user closes the terminal before it is returned.
                val opened = withContext(NonCancellable) { open() }
                transport = opened
                if (!stopping) {
                    driver = scope.launch(start = CoroutineStart.LAZY) {
                        try {
                            run(opened)
                        } catch (error: Exception) {
                            if (!stopping) failed(error)
                        } finally {
                            stop()
                        }
                    }
                }
            } catch (error: Exception) {
                if (!stopping) failed(error)
            } finally {
                pending = false
                if (stopping || driver == null) stop() else driver?.start()
            }
        }
    }

    fun stop() {
        stopping = true
        if (pending || reaping) return
        reaping = true
        val owned = transport
        // Synchronous close only sends the termination request and drops the descriptors.
        val closeFailure = runCatching { owned?.close() }.exceptionOrNull()
        driver?.cancel()
        driver = null
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                owned?.awaitClosed()
            } catch (_: Exception) {
                // Unknown termination is not permission to edit or delete guest files.
                return@launch
            }
            if (closeFailure != null) return@launch
            transport = null
            reaped = true
            val callbacks = afterReap.toList()
            afterReap.clear()
            callbacks.forEach { it() }
        }
    }

    fun afterReap(action: () -> Unit) {
        if (reaped) action() else afterReap += action
    }
}
