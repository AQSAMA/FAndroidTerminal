// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import android.os.*
import android.system.Os
import android.system.OsConstants
import com.termux.terminal.JNI
import io.github.aqsama.fandroidterminal.runtime.SessionTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

// User-service lifecycle follows Shizuku-API demo at a27f6e4151ba7b39965ca47edb2bf0aeed7102e5 (MIT).
/** Shizuku user-service entry point. One service process per session, killed with its owner. */
class RemoteTerminal : IRemoteTerminal.Stub() {
    @Volatile private var pid = 0
    private var master: ParcelFileDescriptor? = null
    private var used = false
    private var client = -1
    private fun checkClient() = check(Binder.getCallingUid() == client) { "Terminal owner changed" }
    override fun uid() = Os.getuid()
    @Synchronized override fun open(owner: IBinder, library: String, cwd: String): ParcelFileDescriptor {
        check(!used && owner.isBinderAlive) { "Unavailable terminal owner" }
        NativeBoundary.checkLibrary(library, "libtermux.so")
        NativeBoundary.requireAbsolute(cwd)
        used = true
        client = Binder.getCallingUid()
        System.load(library)
        owner.linkToDeath({ destroy() }, 0)
        val ids = IntArray(1)
        val fd = JNI.createSubprocess("/system/bin/sh", cwd, arrayOf("/system/bin/sh", "-i"),
            arrayOf("HOME=/data/local/tmp", "PATH=/system/bin:/system/xbin:/vendor/bin", "TERM=xterm-256color", "ANDROID_ROOT=/system", "ANDROID_DATA=/data"), ids, 24, 80, 0, 0)
        check(fd >= 0 && ids[0] > 0) { "Shizuku PTY creation failed" }
        pid = ids[0]
        val handle = ParcelFileDescriptor.adoptFd(fd)
        master = handle
        return try {
            ParcelFileDescriptor.dup(handle.fileDescriptor)
        } catch (failure: Throwable) {
            disconnect()
            throw failure
        }
    }
    @Synchronized override fun resize(rows: Int, columns: Int, width: Int, height: Int) {
        checkClient()
        require(rows in 1..1000 && columns in 1..1000 && width >= 0 && height >= 0)
        master?.let { JNI.setPtyWindowSize(it.fd, rows, columns, width / columns, height / rows) }
    }
    override fun waitForExit(): Int {
        checkClient()
        val child = pid
        check(child > 0) { "Terminal is already closed" }
        val status = JNI.waitFor(child)
        // A reaped child no longer owns the numeric PID. Never signal it from a late close.
        synchronized(this) { if (pid == child) pid = 0 }
        return status
    }

    @Synchronized private fun disconnect() {
        val child = pid
        pid = 0
        if (child > 0) runCatching { Os.kill(-child, OsConstants.SIGKILL) }
        master?.let { runCatching { it.close() } }
        master = null
    }

    override fun close() {
        checkClient()
        disconnect()
    }

    override fun destroy() {
        disconnect()
        kotlin.system.exitProcess(0)
    }
}

/** The descriptor returned by Binder and the output duplicate have distinct owners. */
internal class RemoteTransport private constructor(
    private val remote: IRemoteTerminal,
    private val input: ParcelFileDescriptor.AutoCloseInputStream,
    private val output: ParcelFileDescriptor.AutoCloseOutputStream,
    @Suppress("unused") private val owner: Binder, // Keep the death recipient alive for this session.
    private val release: () -> Unit,
) : SessionTransport {
    private val closed = AtomicBoolean()
    private val terminated = CompletableDeferred<Unit>()
    private val binder = remote.asBinder()

    init {
        try {
            binder.linkToDeath({ terminated.complete(Unit) }, 0)
        } catch (failure: RemoteException) {
            if (binder.isBinderAlive) throw failure
            terminated.complete(Unit)
        }
    }

    override suspend fun read(buffer: ByteArray): Int = withContext(Dispatchers.IO) {
        try { input.read(buffer) } catch (_: IOException) { -1 }
    }

    override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
        check(!closed.get()) { "Terminal closed" }
        output.write(bytes)
    }

    override fun resize(rows: Int, columns: Int, widthPixels: Int, heightPixels: Int) {
        if (!closed.get()) remote.resize(rows, columns, widthPixels, heightPixels)
    }

    override suspend fun awaitExit() = withContext(Dispatchers.IO) { remote.waitForExit() }

    override suspend fun awaitClosed() {
        // destroy is oneway. Live Files must not treat queued Binder teardown as completed.
        terminated.await()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { input.close() }
        runCatching { output.close() }
        runCatching { remote.destroy() }
        release()
    }

    companion object {
        fun attach(remote: IRemoteTerminal, descriptor: ParcelFileDescriptor, owner: Binder, release: () -> Unit): RemoteTransport {
            var duplicate: ParcelFileDescriptor? = null
            return try {
                duplicate = ParcelFileDescriptor.dup(descriptor.fileDescriptor)
                RemoteTransport(remote, ParcelFileDescriptor.AutoCloseInputStream(descriptor),
                    ParcelFileDescriptor.AutoCloseOutputStream(duplicate), owner, release)
            } catch (failure: Throwable) {
                duplicate?.let { runCatching { it.close() } }
                runCatching { descriptor.close() }
                throw failure
            }
        }
    }
}
