// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import io.github.aqsama.fandroidterminal.runtime.AndroidShell
import io.github.aqsama.fandroidterminal.runtime.ExecutionMode
import io.github.aqsama.fandroidterminal.runtime.SessionTransport
import io.github.aqsama.fandroidterminal.runtime.SharedWorkspace
import io.github.aqsama.fandroidterminal.runtime.ShellSpec
import io.github.aqsama.fandroidterminal.runtime.linux.EnvironmentFiles
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import rikka.shizuku.Shizuku

/** A dedicated transport must never fall through to su, even as more modes are added. */
internal suspend fun androidEntry(
    mode: ExecutionMode, base: ShellSpec, shared: String?, authorizeRoot: suspend () -> String,
): ShellSpec = when (mode) {
    ExecutionMode.Android -> base.copy(cwd = shared ?: base.cwd)
    ExecutionMode.Root -> {
        val cwd = ExecutionAccess.quote(shared ?: "/")
        val command = "cd $cwd && exec /system/bin/env -i PATH=/system/bin:/system/xbin:/vendor/bin " +
            "HOME=/ TERM=xterm-256color ANDROID_ROOT=/system ANDROID_DATA=/data /system/bin/sh -i"
        val su = authorizeRoot()
        base.copy(executable = su, arguments = listOf(su, "-c", command))
    }
    ExecutionMode.Shizuku, ExecutionMode.PRoot, ExecutionMode.Chroot ->
        throw IllegalArgumentException("Mode requires a dedicated transport")
}

/** Shizuku broadcasts permission results to every listener. Match only this live request. */
internal class ShizukuRequest {
    private companion object { val nextCode = AtomicInteger(431) }
    val code = nextCode.getAndIncrement()
    private val result = CompletableDeferred<Boolean>()

    fun respond(request: Int, granted: Boolean) {
        if (request == code) result.complete(granted)
    }

    suspend fun await() {
        val granted = withTimeoutOrNull(60_000) { result.await() }
            ?: error("Shizuku authorization timed out")
        check(granted) { "Shizuku authorization denied" }
    }
}

internal fun verifyProvider(expected: Int, current: Int, remote: Int) {
    check(expected >= 0 && current == expected && remote == expected) {
        "Shizuku identity changed. Choose the provider again."
    }
}

private const val SHIZUKU_DOWN = "Shizuku is not running. Start it in the Shizuku app."

class ExecutionAccess(private val context: Context) {
    fun rootBinary(): String? = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su")
        .firstOrNull { File(it).canExecute() }

    suspend fun authorizeRoot(): String = runInterruptible(Dispatchers.IO) {
        val su = rootBinary() ?: error("No root provider found")
        val process = ProcessBuilder(su, "-c", "id -u").redirectErrorStream(true).start()
        try {
            check(process.waitFor(60, TimeUnit.SECONDS)) { "Root authorization timed out" }
            check(process.exitValue() == 0 && process.inputStream.bufferedReader().use { it.readText().trim() == "0" }) {
                "Device root authorization denied"
            }
            su
        } finally {
            process.destroy()
        }
    }

    suspend fun androidSpec(mode: ExecutionMode, workspace: SharedWorkspace): ShellSpec {
        mode.requireAndroidShell()
        val shared = workspace.mountFor(null)?.takeIf { it.start }?.folder?.path
        val base = withContext(Dispatchers.IO) { AndroidShell.specification(context.filesDir, context.cacheDir) }
        return androidEntry(mode, base, shared, ::authorizeRoot)
    }

    fun shizukuStatus(): String = when {
        !Shizuku.pingBinder() -> SHIZUKU_DOWN
        !hasPermission() -> "Authorization required"
        else -> "Authorized · UID ${currentUid()}"
    }

    private fun hasPermission() = Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED

    private fun currentUid(): Int {
        check(Shizuku.pingBinder()) { SHIZUKU_DOWN }
        check(hasPermission()) { "Shizuku authorization denied" }
        return Shizuku.getUid().also { check(it >= 0) { SHIZUKU_DOWN } }
    }

    suspend fun authorizeShizuku() {
        requestShizukuUid()
    }

    /** Capture authority at the foreground choice, not when an asynchronous service opens its PTY. */
    suspend fun requestShizukuUid(): Int {
        currentCoroutineContext().ensureActive()
        check(Shizuku.pingBinder()) { SHIZUKU_DOWN }
        if (!hasPermission()) {
            val request = ShizukuRequest()
            val listener = Shizuku.OnRequestPermissionResultListener { code, result ->
                request.respond(code, result == PackageManager.PERMISSION_GRANTED)
            }
            Shizuku.addRequestPermissionResultListener(listener)
            try {
                Shizuku.requestPermission(request.code)
                request.await()
            } finally {
                Shizuku.removeRequestPermissionResultListener(listener)
            }
        }
        return currentUid()
    }

    suspend fun shizukuTransport(directory: String?): Pair<SessionTransport, Int> =
        shizukuTransport(directory, requestShizukuUid())

    suspend fun shizukuTransport(directory: String?, expectedUid: Int): Pair<SessionTransport, Int> {
        val cwd = directory ?: "/data/local/tmp"
        NativeBoundary.requireAbsolute(cwd)
        check(currentUid() == expectedUid) { "Shizuku identity changed. Choose the provider again." }
        val args = Shizuku.UserServiceArgs(ComponentName(context.packageName, RemoteTerminal::class.java.name))
            .tag(UUID.randomUUID().toString()).daemon(false).processNameSuffix("terminal").version(1)
        val binding = UserServiceBinding(args)
        var acquired: RemoteTransport? = null
        try {
            val remote = binding.connect()
            return withContext(Dispatchers.IO) {
                val owner = Binder()
                val uid = remote.uid()
                verifyProvider(expectedUid, currentUid(), uid)
                val library = File(context.applicationInfo.nativeLibraryDir, "libtermux.so")
                ensureActive()
                val descriptor = remote.open(owner, library.absolutePath, cwd)
                val transport = RemoteTransport.attach(remote, descriptor, owner, binding::release)
                acquired = transport
                transport to uid
            }
        } catch (failure: Throwable) {
            // The caller can be cancelled between owning the descriptor and delivering it.
            withContext(NonCancellable + Dispatchers.IO) {
                acquired?.close() ?: binding.release()
            }
            throw failure
        }
    }

    // Shizuku-API demo a27f6e4151ba7b39965ca47edb2bf0aeed7102e5 (MIT): one binding per PTY.
    private class UserServiceBinding(private val args: Shizuku.UserServiceArgs) {
        private val ready = CompletableDeferred<IRemoteTerminal>()
        private val released = AtomicBoolean()
        private val listener = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (released.get() || !binder.isBinderAlive) unavailable()
                else ready.complete(IRemoteTerminal.Stub.asInterface(binder))
            }
            override fun onServiceDisconnected(name: ComponentName) = unavailable()
            override fun onNullBinding(name: ComponentName) = unavailable()
            override fun onBindingDied(name: ComponentName) = unavailable()
        }

        private fun unavailable() {
            ready.completeExceptionally(IllegalStateException("Shizuku service disconnected"))
        }

        suspend fun connect(): IRemoteTerminal {
            Shizuku.bindUserService(args, listener)
            return withTimeoutOrNull(20_000) { ready.await() } ?: error("Shizuku service timed out")
        }

        fun release() {
            if (!released.compareAndSet(false, true)) return
            ready.cancel()
            runCatching { Shizuku.unbindUserService(args, listener, true) }
        }
    }

    suspend fun chrootSpec(root: File, environment: LinuxEnvironment, shared: File?): ShellSpec =
        prepareChroot(root, environment, shared, repair = false)

    /** Only the explicit recovery call may supply the native repair sentinel. */
    private suspend fun prepareChroot(
        root: File, environment: LinuxEnvironment, shared: File?, repair: Boolean,
    ): ShellSpec = withContext(Dispatchers.IO) {
        val files = EnvironmentFiles(File(context.filesDir, "environments"))
        require(root == files.root(environment.id)) { "Invalid environment root" }
        val directory = if (repair) "!repair" else environment.startDirectory.also(NativeBoundary::requireAbsolute)
        NativeBoundary.requireAbsolute(environment.shell)
        shared?.let { NativeBoundary.requireAbsolute(it.path) }
        val app = context.applicationInfo
        val argv = listOf(
            "/system/bin/app_process", "/system/bin", RootChroot::class.java.name,
            "${app.nativeLibraryDir}/libchroot.so", root.path, app.uid.toString(),
            shared?.path.orEmpty(), directory, environment.shell,
        ) + environment.guestVariables()
        val command = "CLASSPATH=${quote(app.sourceDir)} " + argv.joinToString(" ", transform = ::quote)
        val su = authorizeRoot()
        ShellSpec(
            su, listOf(su, "-c", command), context.filesDir.path,
            mapOf("PATH" to "/system/bin:/system/xbin", "ANDROID_ROOT" to "/system", "ANDROID_DATA" to "/data"),
            cleanupOnHangup = true,
        )
    }

    suspend fun repairOwnership(environment: LinuxEnvironment): String = withContext(Dispatchers.IO) {
        val root = EnvironmentFiles(File(context.filesDir, "environments")).root(environment.id)
        val spec = prepareChroot(root, environment, null, repair = true)
        val process = ProcessBuilder(spec.arguments).redirectErrorStream(true)
            .apply { environment().putAll(spec.environment) }.start()
        try {
            check(process.waitFor(60, TimeUnit.SECONDS)) {
                "Ownership recovery is still running; retry after it finishes"
            }
            check(process.exitValue() == 0) { "Ownership recovery failed or root-chroot is still running" }
            "App ownership restored"
        } finally {
            process.destroy()
        }
    }

    companion object { fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'" }
}
