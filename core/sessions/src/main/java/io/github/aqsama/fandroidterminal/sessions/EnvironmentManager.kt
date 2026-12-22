// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import android.content.Context
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.aqsama.fandroidterminal.runtime.SharedWorkspace
import io.github.aqsama.fandroidterminal.runtime.ShellSpec
import io.github.aqsama.fandroidterminal.runtime.linux.*
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Field identity survives asynchronous filesystem validation without parsing diagnostic text. */
class GuestSettingsFailure(val field: Field, message: String) : IllegalArgumentException(message) {
    enum class Field { StartingFolder, ShellProgram }
}

/** Service-owned coordinator. Entry points use Main; EnvironmentTask workers use IO. */
class EnvironmentManager(private val context: Context, private val scope: CoroutineScope) {
    data class PackageSnapshot(val packages: List<GuestPackage>, val readAt: Long, val refreshedAt: Long? = null)

    val defaults = GuestDefaults(context)
    val files = EnvironmentFiles(File(context.filesDir, "environments"))
    // A package without extracted native libraries can still use the Android shell, VM,
    // backups and settings. Resolve and validate the runtime path only at a Linux launch.
    private val nativeDir: File get() = File(checkNotNull(context.applicationInfo.nativeLibraryDir) {
        "The native Linux runtime isn't available in this installation"
    }).also { check(it.isAbsolute) { "Invalid native runtime path" } }
    private val records = EnvironmentRecords(files)
    private val operations = EnvironmentOperations(scope) { TerminalService.ensureStarted(context) }
    private val catalogs = GuestPackages(files) { nativeDir }
    private val mutableError = MutableStateFlow<String?>(null)

    val environments = records.environments
    val progress = operations.progress
    val packageBatchRunning = operations.batchRunning
    val packageBatchOutcomes = operations.batchOutcomes
    val packages = catalogs.packages
    val packageReview = catalogs.reviews
    val packageOutput = catalogs.output
    data class PackageResult(val outcome: String, val interruptedWrite: Boolean)

    val packageResults = catalogs.results
    val operationResults = MutableStateFlow<Map<String, String>>(emptyMap())
    val workspaceRestore = MutableStateFlow<WorkspaceBackup.PreparedRestore?>(null)
    val error = mutableError.asStateFlow()
    val supported: Boolean get() = Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a"
    var isLoaded by mutableStateOf(false)
        private set

    init {
        scope.launch {
            try {
                withContext(Dispatchers.IO) { records.open(context.cacheDir) }
                isLoaded = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                reportError("Cannot read environments: ${failure.message}. Restart after checking storage.")
            }
        }
    }

    fun closePreparedRestore() {
        val prepared = workspaceRestore.value ?: return
        if (workspaceRestore.compareAndSet(prepared, null)) {
            scope.launch(NonCancellable + Dispatchers.IO) { prepared.close() }
        }
    }

    fun reportError(message: String) { mutableError.value = message }
    fun dismissError() { mutableError.value = null }

    /** Called on main before and after building a launch spec across I/O. */
    fun canLaunch(id: String): Boolean {
        val queued = if (packageBatchRunning.value) packageBatchOutcomes.value.keys else emptySet()
        return canStartGuest(id, progress.value.keys, queued, environments.value.any { it.id == id && it.ready })
    }

    private fun admit(targets: Set<String>) {
        operations.requireIdle()
        check(isLoaded) { "Environments are still loading. Try again shortly." }
        files.requireAppAccess(targets)
        dismissError()
    }

    private fun requireSpace() {
        check(environments.value.size < 20) { "Environment limit reached (20)" }
    }

    private fun SessionManager.requireClosed(id: String, message: String) {
        check(sessions.value.none { it.environmentId == id }) { message }
    }

    fun create(name: String, distribution: String = "debian") {
        requireSpace()
        val image = LinuxImages.get(distribution)
        startInstall(LinuxEnvironment(
            id = UUID.randomUUID().toString(),
            name = EnvironmentFiles.validateName(name),
            shell = image.shell,
            distribution = distribution,
            release = image.version,
            packagePlan = defaults.profile(distribution),
            inheritShell = true,
            inheritDirectory = true,
        ))
    }

    fun rename(id: String, name: String) {
        admit(setOf(id))
        val renamed = records.get(id).copy(name = EnvironmentFiles.validateName(name))
        operations.submit(id, EnvironmentTask("Saving name…", completed = { failure ->
            if (failure != null) reportError("Could not save name: ${operationOutcome(failure)}. Check storage and retry.")
        }) { _, _ -> records.save(renamed) }, foreground = false)
    }

    fun install(id: String) = startInstall(records.get(id))

    private fun startInstall(guest: LinuxEnvironment) {
        val id = guest.id
        admit(setOf(id))
        check(supported) { "Linux requires an ARM64 Android device" }
        check(!guest.ready) { "Environment is already installed" }
        check(!guest.state.startsWith("Delet")) { "Retry deletion first" }
        operations.submit(id, task(id, "Preparing installation…") { cancel, report ->
            val ready = guest.copy(state = "Ready", provisioning = if (guest.packagePlan.isBlank()) "" else "Pending")
            try {
                records.save(guest.copy(state = "Installing"))
                GuestBootstrap(files, nativeDir, ::tools).install(guest, cancel, report)
                records.save(if (guest.packagePlan.isBlank()) resolveDefaults(ready) else ready)
            } catch (failure: Exception) {
                val latest = environments.value.firstOrNull { it.id == id } ?: guest
                recoverInstallation(latest, failure, files, records::save) { result, saveError ->
                    records.publish(result)
                    reportError("Cannot save environment status: ${saveError.message}. Files are preserved; check storage and reopen the app.")
                }
                throw failure
            }
            // Once promotion is committed, package errors never demote the guest.
            if (guest.packagePlan.isNotBlank()) provision(ready, cancel, report)
        })
    }

    fun cancel(id: String) = operations.cancel(id)

    fun delete(id: String, sessions: SessionManager) {
        admit(setOf(id))
        sessions.requireClosed(id, "Close all sessions for this environment before deleting it")
        val guest = records.get(id)
        operations.submit(id, EnvironmentTask("Deleting environment files…", completed = { failure ->
            if (failure == null) {
                operationResults.update { it - id }
                catalogs.invalidate(id, dropCatalog = true)
            } else reportError("Deletion incomplete: ${operationOutcome(failure)}. Check storage and retry deletion.")
        }) { cancel, _ -> records.delete(guest, cancel) })
    }

    private fun task(
        id: String,
        label: String,
        accepted: () -> Unit = {},
        completed: (Exception?) -> Unit = {},
        work: suspend (() -> Unit, (String) -> Unit) -> Unit,
    ) = EnvironmentTask(label, accepted, { failure ->
        if (failure != null && mutableError.value == null) {
            reportError(if (failure is CancellationException)
                "Operation cancelled. Completed deletions cannot be undone; partial exports can be discarded."
            else "${operationOutcome(failure)}. Check storage and retry.")
        }
        operationResults.update { it + (id to operationOutcome(failure)) }
        try {
            completed(failure)
        } finally {
            // onDestroy can race the final transfer of a freshly prepared review to Main.
            if (id == "workspace-backup" && !scope.isActive) closePreparedRestore()
        }
    }, work)

    /** Arbitrary storage operations can change the registry, even on partial failure. */
    fun operation(
        id: String,
        label: String,
        completed: (Exception?) -> Unit = {},
        targets: Set<String>? = null,
        onAccepted: () -> Unit = {},
        work: suspend (EnvironmentFiles, () -> Unit, (String) -> Unit) -> Unit,
    ) {
        admit(targets ?: when (id) {
            "workspace-backup" -> environments.value.mapTo(mutableSetOf()) { it.id }
            "restore" -> emptySet()
            else -> setOf(id)
        })
        operations.submit(id, task(id, label, onAccepted, completed) { cancel, report ->
            try {
                work(files, cancel, report)
            } finally {
                // Synchronous on the same IO worker, even if the original job was cancelled.
                try {
                    records.reload()
                } catch (_: Exception) {
                    reportError("Could not refresh environments. Reopen before retrying.")
                }
            }
        })
    }

    fun fileOperation(
        id: String,
        sessions: SessionManager,
        label: String,
        completed: (Exception?) -> Unit = {},
        work: (GuestFiles) -> Unit,
    ) {
        sessions.requireClosed(id, "Close this environment’s sessions before using Files to prevent concurrent path changes. Nothing will be terminated automatically.")
        admit(setOf(id))
        check(records.get(id).ready) { "Environment is not ready" }
        // Confined GuestFiles never changes an instance record. A directory listing or
        // SAF request should not deserialize every other guest's settings.
        operations.submit(id, task(id, label, completed = completed) { cancel, _ ->
            work(GuestFiles(files.root(id), cancel))
        })
    }

    /**
     * Live PRoot browsing lends the UI a single immutable snapshot, never a guest
     * file handle or arbitrary worker. A changed session roster invalidates the
     * result, even if a transient elevated owner has already closed again.
     */
    fun browseLive(
        id: String,
        sessions: SessionManager,
        label: String,
        path: String,
        preview: Boolean,
        completed: (Result<ReadOnlyGuestFiles.Snapshot>) -> Unit,
    ) {
        operations.requireIdle()
        val owners = sessions.sessions.value
        val target = setOf(id)
        fun checkOwners() {
            check(sessions.sessions.value === owners && records.get(id).ready &&
                owners.none { it.environmentId == id && it.status.value == SessionStatus.Closing } &&
                canBrowseLive(id, owners.map { it.environmentId to it.mode })) {
                "Environment is busy or unavailable"
            }
        }
        check(isLoaded) { "Environments are still loading. Try again shortly." }
        checkOwners()
        var snapshot: ReadOnlyGuestFiles.Snapshot? = null
        operations.submit(id, EnvironmentTask(label, completed = { failure ->
            val result = try {
                if (failure != null) throw failure
                checkOwners()
                Result.success(checkNotNull(snapshot))
            } catch (error: Exception) {
                Result.failure(error)
            }
            completed(result)
        }) { cancel, _ ->
            checkOwners()
            files.requireAppAccess(target)
            snapshot = ReadOnlyGuestFiles.inspect(files, id, path, preview)
            cancel()
            files.requireAppAccess(target)
            checkOwners()
        }, foreground = false)
    }

    fun saveSettings(environment: LinuxEnvironment, sessions: SessionManager, completed: (Exception?) -> Unit = {}) {
        environment.validated()
        sessions.requireClosed(environment.id, "Close this environment's sessions before changing guest settings. New sessions use these values.")
        check(records.get(environment.id).ready) { "Environment is not ready" }
        operation(environment.id, "Saving settings…", completed) { files, cancel, _ ->
            val tree = GuestFiles(files.root(environment.id), cancel)
            if (!Files.isDirectory(tree.resolve(environment.startDirectory))) {
                throw GuestSettingsFailure(GuestSettingsFailure.Field.StartingFolder, "Starting directory does not exist")
            }
            if (!EnvironmentStartup.acceptsExecutable(tree, environment.shell)) {
                throw GuestSettingsFailure(GuestSettingsFailure.Field.ShellProgram, "Guest shell is not executable")
            }
            tree.write("/etc/resolv.conf", "nameserver ${environment.dns}\n".byteInputStream(), true)
            files.save(environment)
        }
    }

    fun snapshot(id: String, sessions: SessionManager, output: (() -> OutputStream)? = null) {
        val guest = records.get(id)
        check(!File(files.instance(id), "root-access.pending").exists()) { "Recover root ownership in Working mode first" }
        check(guest.ready)
        if (output == null) requireSpace()
        sessions.requireClosed(id, "Close all sessions for this environment for a consistent snapshot. Nothing will be terminated automatically.")
        operation(id, if (output == null) "Cloning…" else "Exporting backup…") { files, cancel, report ->
            val backup = EnvironmentBackup(files, cancel, report)
            if (output != null) {
                output().use { backup.export(guest, it) }
            } else {
                val archive = File.createTempFile("clone-", ".partial", context.cacheDir)
                try {
                    archive.outputStream().use { backup.export(guest, it) }
                    cancel()
                    archive.inputStream().use { backup.restore(it, guest.name.take(50) + " copy") }
                } finally {
                    archive.delete()
                }
            }
        }
    }

    fun restore(input: () -> InputStream) {
        requireSpace()
        operation("restore", "Restoring backup…") { files, cancel, report ->
            input().use { EnvironmentBackup(files, cancel, report).restore(it) }
        }
    }

    private fun provision(guest: LinuxEnvironment, cancel: () -> Unit, report: (String) -> Unit) {
        report("Provisioning packages…")
        records.provision(guest, { resolveDefaults(it) }) {
            val names = PackageMetadata.names(guest.packagePlan)
            catalogs.Worker(guest, cancel).provision(names)
        }
    }

    fun retryProvision(id: String, sessions: SessionManager, plan: String?) {
        sessions.requireClosed(id, "Close this environment’s sessions first")
        val guest = records.get(id)
        check(guest.ready)
        plan?.let { PackageMetadata.names(it) }
        admit(setOf(id))
        operations.submit(id, task(id, "Provisioning packages…", accepted = {
            // Partial installations invalidate both the catalog and any earlier simulation.
            if (!plan.isNullOrBlank()) catalogs.invalidate(id, dropCatalog = true)
        }) { cancel, report ->
            if (plan.isNullOrBlank()) {
                records.save(guest.copy(packagePlan = plan ?: guest.packagePlan, provisioning = "Skipped"))
            } else {
                provision(guest.copy(packagePlan = plan), cancel, report)
            }
        })
    }

    fun batchPackages(plans: Map<String, List<String>>, sessions: SessionManager, action: String) {
        require(plans.isNotEmpty() && plans.size <= 20)
        require(PackageChange.forAction(action) != null)
        val targets = plans.mapValues { (_, names) -> names.toList() }
        admit(targets.keys)
        operations.batch(targets.keys) { id ->
            files.requireAppAccess(setOf(id))
            packageTask(id, sessions, action, targets.getValue(id))
        }
    }

    fun packageAction(id: String, sessions: SessionManager, action: String, names: List<String> = emptyList()) {
        admit(setOf(id))
        operations.submit(id, packageTask(id, sessions, action, names))
    }

    private fun packageTask(id: String, sessions: SessionManager, action: String, names: List<String>): EnvironmentTask {
        sessions.requireClosed(id, "Close this environment’s sessions before package operations. No sessions are terminated automatically.")
        val guest = records.get(id)
        check(!File(files.instance(id), "root-access.pending").exists()) { "Recover root ownership in Working mode first" }
        check(guest.ready)
        val selected = PackageMetadata.names(names.joinToString(" "))
        catalogs.verify(id, action, selected)
        return task(id, "Packages: $action",
            accepted = { catalogs.invalidate(id) },
            completed = { failure -> catalogs.completed(id, action, selected, failure) },
        ) { cancel, report ->
            catalogs.Worker(guest, cancel).perform(action, selected, report)
        }
    }

    private fun tools(): String = context.assets.open("fandroid-tools").bufferedReader().use { it.readText() }

    fun installOpenCode(id: String, sessions: SessionManager, saveLauncher: suspend (CliLauncher) -> Unit) {
        val guest = records.get(id)
        check(guest.ready)
        check(guest.distribution in listOf("debian", "ubuntu")) {
            "This OpenCode build requires ARM64 glibc; choose Debian or Ubuntu."
        }
        sessions.requireClosed(id, "Close this environment’s sessions first")
        val prerequisites = listOf("ca-certificates", "curl", "tar")
        catalogs.verify(id, "Install", prerequisites)
        admit(setOf(id))
        operations.submit(id, task(id, "Installing OpenCode…",
            accepted = { catalogs.invalidate(id, dropCatalog = true) },
        ) { cancel, _ ->
            catalogs.Worker(guest, cancel).installTool(prerequisites, ::tools)
            val launcher = CliLauncher(UUID.randomUUID().toString(), "OpenCode", id,
                guest.startDirectory, listOf("/usr/local/bin/opencode"))
            withContext(Dispatchers.Main) { saveLauncher(launcher) }
        })
    }

    suspend fun launcherSpecification(launcher: CliLauncher, project: Boolean = false): ShellSpec {
        val approved = launcher.validated()
        val id = approved.environmentId
        val guest = environments.value.firstOrNull { it.id == id }
            ?: error("Launcher environment unavailable. Edit the shortcut.")
        check(canLaunch(id)) { "Environment is busy or unavailable" }
        return withContext(Dispatchers.IO) {
            val shared = SharedWorkspace(context).mountFor(id)?.folder
            files.requireAppAccess(setOf(id))
            val root = files.root(id)
            val tree = GuestFiles(root)
            if (project) LinuxLaunch.checkProject(tree, approved.directory)
            check(Files.isDirectory(tree.resolve(approved.directory))) { "Launcher directory unavailable. Edit the shortcut." }
            check(EnvironmentStartup.acceptsExecutable(tree, approved.arguments.first())) {
                "Tool unavailable. Install a compatible package in Packages, or repair its executable path."
            }
            LinuxLaunch.specification(nativeDir, root, File(files.instance(id), "runtime-tmp"),
                guest.copy(startDirectory = approved.directory), approved.arguments,
                shared = shared)
        }
    }

    private fun resolveDefaults(
        guest: LinuxEnvironment,
        tree: GuestFiles = GuestFiles(files.root(guest.id)),
        directory: String? = null,
    ): LinuxEnvironment {
        val preferences = defaults.resolve(guest.distribution)
        return EnvironmentStartup.resolve(guest, tree,
            preferences.shell.takeIf { guest.inheritShell },
            preferences.directory.takeIf { guest.inheritDirectory },
            directory)
    }

    fun readStartingDirectory(id: String, sessions: SessionManager, completed: (Result<String>) -> Unit) {
        val guest = records.get(id)
        var directory = guest.startDirectory
        fileOperation(id, sessions, "Resolving starting directory…", { failure ->
            completed(if (failure == null) Result.success(directory) else Result.failure(failure))
        }) { tree -> directory = resolveDefaults(guest, tree).startDirectory }
    }

    suspend fun specification(id: String, directory: String? = null, chroot: Boolean = false, project: Boolean = false): ShellSpec {
        val guest = records.get(id)
        check(canLaunch(id)) { "Environment is not ready" }
        return withContext(Dispatchers.IO) {
            val mount = SharedWorkspace(context).mountFor(id)
            if (!chroot) files.requireAppAccess(setOf(id))
            val root = files.root(id)
            if (project) {
                check(!chroot)
                LinuxLaunch.checkProject(GuestFiles(root), requireNotNull(directory))
            }
            val start = directory ?: "/shared".takeIf { mount?.start == true }
            val resolved = if (start == "/shared") {
                resolveDefaults(guest, GuestFiles(root)).copy(startDirectory = "/shared")
            } else resolveDefaults(guest, GuestFiles(root), start)
            if (chroot) ExecutionAccess(context).chrootSpec(root, resolved, mount?.folder)
            else LinuxLaunch.specification(nativeDir, root, File(files.instance(id), "runtime-tmp"),
                resolved, shared = mount?.folder)
        }
    }
}
