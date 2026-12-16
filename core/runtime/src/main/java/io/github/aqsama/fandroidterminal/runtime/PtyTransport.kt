// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.termux.terminal.JNI
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*

/** Independent read/write descriptors allow close to interrupt a blocked pipe in either direction. */
class PtyTransport private constructor(
    private val process: Child,
    private val master: ParcelFileDescriptor,
    private val input: ParcelFileDescriptor.AutoCloseInputStream,
    private val output: ParcelFileDescriptor.AutoCloseOutputStream,
) : SessionTransport {
    private val closed = AtomicBoolean()
    private val descriptorLock = Any()

    override suspend fun read(buffer: ByteArray): Int = withContext(Dispatchers.IO) {
        if (closed.get()) return@withContext -1
        try {
            input.read(buffer)
        } catch (error: IOException) {
            // Linux PTY masters report EIO when the final slave closes.
            if (closed.get() || (error.cause as? ErrnoException)?.errno == OsConstants.EIO) -1 else throw error
        }
    }

    override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
        if (closed.get()) throw IOException("Terminal is closed")
        // AutoCloseOutputStream is a FileOutputStream; no buffered flush on every keystroke.
        output.write(bytes)
    }

    override fun resize(rows: Int, columns: Int, widthPixels: Int, heightPixels: Int) {
        require(rows in 1..1000 && columns in 1..1000)
        synchronized(descriptorLock) {
            if (!closed.get()) JNI.setPtyWindowSize(
                master.fd, rows, columns,
                widthPixels.coerceIn(0, 65535) / columns,
                heightPixels.coerceIn(0, 65535) / rows,
            )
        }
    }

    override suspend fun awaitExit(): Int = process.exit.await()

    override suspend fun awaitClosed() {
        process.exit.await()
    }

    override fun close() {
        synchronized(descriptorLock) {
            if (!closed.compareAndSet(false, true)) return
            process.hangup()
            runCatching { output.close() }
            runCatching { input.close() }
            runCatching { master.close() }
        }
    }

    /** Started before duplicating descriptors: even an EMFILE midway through open must be reaped. */
    private class Child(private val pid: Int, private val cleanupOnHangup: Boolean) {
        val exit = reapers.async { JNI.waitFor(pid) }

        fun hangup() {
            signal(OsConstants.SIGHUP)
            if (!cleanupOnHangup && !exit.isCompleted) {
                killer.schedule({ signal(OsConstants.SIGKILL) }, 500, TimeUnit.MILLISECONDS)
            }
        }

        private fun signal(signal: Int) {
            if (!exit.isCompleted) runCatching { Os.kill(-pid, signal) }
            if (!exit.isCompleted) runCatching { Os.kill(pid, signal) }
        }
    }

    companion object {
        // Process lifetime is independent of the caller waiting for a status or switching tabs.
        private val reapers = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val killer = Executors.newSingleThreadScheduledExecutor { task ->
            Thread(task, "pty-close").apply { isDaemon = true }
        }

        suspend fun open(spec: ShellSpec, rows: Int = 24, columns: Int = 80): PtyTransport {
            require(rows in 1..1000 && columns in 1..1000)
            // Dispatch back to a cancelled caller can discard the result of withContext.
            var created: PtyTransport? = null
            try {
                return withContext(Dispatchers.IO) {
                    acquire(spec, rows, columns).also { created = it }
                }
            } catch (error: Throwable) {
                created?.let { opened ->
                    withContext(NonCancellable) {
                        opened.close()
                        opened.awaitClosed()
                    }
                }
                throw error
            }
        }

        private suspend fun acquire(spec: ShellSpec, rows: Int, columns: Int): PtyTransport {
            val ids = IntArray(1)
            val fd = JNI.createSubprocess(
                spec.executable, spec.cwd, spec.arguments.toTypedArray(),
                spec.environmentVector(), ids, rows, columns, 0, 0,
            )
            check(fd >= 0) { "Unable to start shell" }
            if (ids[0] <= 0) {
                JNI.close(fd)
                error("Missing shell process ID")
            }
            val child = Child(ids[0], spec.cleanupOnHangup)
            var master: ParcelFileDescriptor? = null
            var reader: ParcelFileDescriptor? = null
            var writer: ParcelFileDescriptor? = null
            try {
                val owned = ParcelFileDescriptor.adoptFd(fd)
                master = owned
                reader = ParcelFileDescriptor.dup(owned.fileDescriptor)
                writer = ParcelFileDescriptor.dup(owned.fileDescriptor)
                return PtyTransport(child, owned, ParcelFileDescriptor.AutoCloseInputStream(reader),
                    ParcelFileDescriptor.AutoCloseOutputStream(writer))
            } catch (error: Throwable) {
                child.hangup()
                runCatching { writer?.close() }
                runCatching { reader?.close() }
                runCatching { master?.close() ?: JNI.close(fd) }
                // The caller cannot retain a lease through a failure that hides the child.
                withContext(NonCancellable) { child.exit.await() }
                throw error
            }
        }
    }
}
