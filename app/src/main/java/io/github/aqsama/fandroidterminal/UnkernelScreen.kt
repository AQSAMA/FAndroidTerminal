// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun runtimeError(error: Exception): Int = when (error) {
    is UnkernelImage.IntegrityFailure -> R.string.unkernel_integrity_failed
    is UnkernelImage.TransferFailure -> R.string.unkernel_transfer_failed
    is java.io.IOException -> R.string.unkernel_storage_failed
    else -> R.string.unkernel_install_failed
}

internal enum class UnkernelStopDialog { Stop, Recover, Force, Downloads }

/** A WebView holds a live VM, not just a document. Retain across rotation, but never the old Activity. */
@SuppressLint("StaticFieldLeak")
internal class UnkernelOwner : ViewModel() {
    var state by mutableStateOf<UnkernelImage.State?>(null)
    var packages by mutableStateOf(false)
    var progress by mutableFloatStateOf(0f)
    var installing by mutableStateOf(false)
    var error by mutableIntStateOf(0)
    var phase by mutableStateOf("")
    var guest by mutableStateOf<WebView?>(null)
    var stopDialog by mutableStateOf<UnkernelStopDialog?>(null)
    private var inputCallback: Job? = null
    private var inputAttempt = 0
    private var stopWatchdog: Job? = null
    private var job: Job? = null
    private var mountedDownloads = false
    private var generation = 0
    private val packageRestart = PackageRestart()

    fun check(context: Context) {
        if (state != null || installing) return
        job = viewModelScope.launch {
            try {
                state = UnkernelImage.state(withContext(Dispatchers.IO) { context.noBackupFilesDir })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = UnkernelImage.State.Repair
                error = runtimeError(e)
            }
        }
    }

    fun start(context: Context) = boot(context, packages)

    private fun boot(context: Context, downloads: Boolean) {
        if (installing || state == null || guest != null) return
        // Consume the switch at entry, not after async verification. A failed boot,
        // cancelled transfer or later return to this screen starts offline again.
        packages = false
        progress = 0f
        error = 0
        phase = ""
        installing = true
        job = viewModelScope.launch {
            try {
                val root = withContext(Dispatchers.IO) { context.noBackupFilesDir }
                // An offline Start never silently downloads a missing/corrupt image.
                val dir = if (state == UnkernelImage.State.Ready) {
                    state = UnkernelImage.state(root)
                    if (state != UnkernelImage.State.Ready) {
                        if (state == UnkernelImage.State.Repair) error = R.string.unkernel_integrity_failed
                        return@launch
                    }
                    UnkernelImage.directory(root)
                } else UnkernelImage.install(root) { progress = it }
                state = UnkernelImage.State.Ready
                phase = "boot"
                val id = ++generation
                currentCoroutineContext().ensureActive()
                mountedDownloads = downloads
                guest = unkernelWebView(context, dir, downloads) { status ->
                    if (id == generation) guestPhase(status)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = if (phase == "boot") R.string.unkernel_webview else runtimeError(e)
            } finally {
                installing = false
            }
        }
    }

    fun cancel() {
        packages = false
        packageRestart.clear()
        job?.cancel()
    }

    private fun saveUnconfirmed() {
        packageRestart.clear()
        phase = "unsaved"
        stopDialog = UnkernelStopDialog.Recover
    }

    private fun guestPhase(status: String) {
        when (status) {
            "downloads" -> {
                // A page event may request a native review, NEVER grant network access.
                if (!mountedDownloads && phase == "active" && stopDialog == null) {
                    stopDialog = UnkernelStopDialog.Downloads
                }
                runCatching { guest?.evaluateJavascript("void window.acknowledgePackageReview?.()", null) }
            }
            "sync" -> Unit // Native request owns its own deadline, even if the page hangs.
            "active" -> if (phase != "sync" && phase != "unsaved") phase = status
            "unsaved" -> {
                stopWatchdog?.cancel()
                saveUnconfirmed()
            }
            else -> {
                stopWatchdog?.cancel()
                if (status != "off" || phase != "sync") packageRestart.clear()
                phase = status
                if (status == "off" || status == "crashed" || stopDialog == UnkernelStopDialog.Downloads) stopDialog = null
            }
        }
    }

    fun requestStopDialog(web: WebView) {
        if (inputCallback?.isActive == true || stopDialog != null) return
        val attempt = ++inputAttempt
        fun prompt() {
            if (guest === web && inputAttempt == attempt && stopDialog == null &&
                phase in setOf("active", "busy")
            ) stopDialog = UnkernelStopDialog.Stop
        }
        inputCallback = viewModelScope.launch {
            delay(1_200) // Android Back cannot be held hostage by an unresponsive renderer.
            prompt()
        }
        try {
            web.evaluateJavascript("window.closeManager?.() || false") {
                if (guest !== web || inputAttempt != attempt || inputCallback?.isActive != true) return@evaluateJavascript
                inputCallback?.cancel()
                if (it != "true") prompt()
            }
        } catch (_: IllegalStateException) {
            inputCallback?.cancel()
            prompt()
        }
    }

    fun saveAndStop(web: WebView) {
        if (guest !== web) return
        val review = stopDialog ?: return
        if (review == UnkernelStopDialog.Downloads && (phase != "active" || mountedDownloads)) return
        packageRestart.confirm(generation, review)
        stopDialog = null
        phase = "sync"
        stopWatchdog?.cancel()
        stopWatchdog = viewModelScope.launch {
            delay(20_000)
            if (guest === web && phase == "sync") saveUnconfirmed()
        }
        try {
            web.evaluateJavascript("void window.requestSyncAndStop?.()", null)
        } catch (_: IllegalStateException) {
            stopWatchdog?.cancel()
            saveUnconfirmed()
        }
    }

    /** Only a confirmed, clean stop may restart. Never carry permission to a later launch. */
    fun finish(context: Context): Boolean {
        if (phase != "off") return false
        val restart = packageRestart.consume(generation)
        close()
        if (restart && state == UnkernelImage.State.Ready) {
            boot(context, downloads = true)
            return false
        }
        return true
    }

    fun close() {
        packageRestart.clear()
        generation++
        inputCallback?.cancel()
        stopWatchdog?.cancel()
        val old = guest
        guest = null
        stopDialog = null
        packages = false
        mountedDownloads = false
        phase = ""
        if (old != null) {
            (old.parent as? ViewGroup)?.removeView(old)
            old.destroy()
        }
    }

    override fun onCleared() = close()
}

@Composable
internal fun UnkernelScreen(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val activity = LocalActivity.current as ComponentActivity
    val owner = remember(activity) { ViewModelProvider(activity)[UnkernelOwner::class.java] }
    val web = owner.guest
    val phase = owner.phase
    var licenses by remember { mutableStateOf(false) }
    LaunchedEffect(owner) { owner.check(context) }
    LaunchedEffect(phase) {
        when (phase) {
            "off" -> if (owner.finish(context)) onBack()
            "crashed" -> { owner.close(); owner.error = R.string.unkernel_crashed }
            "boot" -> { delay(45_000); if (owner.phase == "boot") owner.phase = "timeout" }
        }
    }
    fun back() {
        when {
            web == null -> { owner.cancel(); onBack() }
            phase in setOf("error", "unsupported", "ended") -> owner.close()
            phase == "sync" || phase == "off" || phase == "crashed" -> Unit
            phase == "unsaved" -> owner.stopDialog = UnkernelStopDialog.Recover
            phase == "boot" || phase == "timeout" -> owner.stopDialog = UnkernelStopDialog.Stop
            else -> owner.requestStopDialog(web)
        }
    }
    BackHandler { back() }
    Column(Modifier.fillMaxSize()) {
        ScreenBar(stringResource(R.string.unkernel_title), if (web == null) R.drawable.ic_terminal else null, back = ::back) {
            if (web != null && phase in setOf("active", "unsaved")) {
                TextButton(onClick = ::back) { Text(stringResource(R.string.unkernel_exit_hint)) }
            }
            if (web == null) IconButton(onClick = { licenses = true }) {
                Icon(painterResource(R.drawable.ic_info), stringResource(R.string.licenses_label))
            }
        }
        if (web == null) {
            UnkernelLaunch(owner, start = { owner.start(context) })
        } else if (phase != "crashed" && phase != "off") {
            if (phase == "boot" || phase == "sync") LinearProgressIndicator(Modifier.fillMaxWidth())
            if (phase in setOf("timeout", "busy", "unsaved")) {
                val text = when (phase) {
                    "busy" -> R.string.unkernel_busy
                    "unsaved" -> R.string.unkernel_unsaved
                    else -> R.string.unkernel_webview
                }
                Text(stringResource(text), Modifier.padding(12.dp), color = MaterialTheme.colorScheme.error)
            }
            AndroidView(
                factory = { current ->
                    (web.parent as? ViewGroup)?.removeView(web)
                    (web.context as MutableContextWrapper).baseContext = current
                    web.onResume()
                    web
                },
                modifier = Modifier.fillMaxWidth().weight(1f),
                onReset = null,
                onRelease = {
                    if (owner.guest === it && owner.phase != "crashed") {
                        it.evaluateJavascript("void window.syncDisk?.()", null)
                        it.onPause()
                        (it.context as MutableContextWrapper).baseContext = context
                    }
                },
            )
        }
    }
    val stopDialog = owner.stopDialog
    if (stopDialog != null && web != null) {
        val force = stopDialog == UnkernelStopDialog.Force
        val recover = stopDialog == UnkernelStopDialog.Recover
        AlertDialog(
            onDismissRequest = { owner.stopDialog = null },
            title = { Text(stringResource(when (stopDialog) {
                UnkernelStopDialog.Downloads -> R.string.vm_allow_title
                UnkernelStopDialog.Stop -> R.string.unkernel_stop_title
                UnkernelStopDialog.Recover -> R.string.unkernel_recover_title
                UnkernelStopDialog.Force -> R.string.unkernel_force_title
            })) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(when (stopDialog) {
                        UnkernelStopDialog.Downloads -> R.string.vm_allow_body
                        UnkernelStopDialog.Stop -> R.string.unkernel_stop_body
                        UnkernelStopDialog.Recover -> R.string.unkernel_unsaved
                        UnkernelStopDialog.Force -> R.string.unkernel_force_body
                    }))
                    if (recover) TextButton(onClick = { owner.stopDialog = UnkernelStopDialog.Force }) {
                        Text(stringResource(R.string.unkernel_force_stop), color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                if (force) Button(
                    onClick = { if (owner.guest === web) { owner.close(); onBack() } },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) { Text(stringResource(R.string.unkernel_force_stop)) }
                else Button(onClick = { owner.saveAndStop(web) }) {
                    Text(stringResource(when {
                        stopDialog == UnkernelStopDialog.Downloads -> R.string.vm_allow_action
                        recover -> R.string.unkernel_save_retry
                        else -> R.string.unkernel_stop
                    }))
                }
            },
            dismissButton = {
                TextButton(onClick = { owner.stopDialog = if (force) UnkernelStopDialog.Recover else null }) {
                    Text(stringResource(if (recover) R.string.unkernel_keep_open else R.string.cancel_label))
                }
            },
        )
    }
    if (licenses) {
        val notices by produceState("") {
            value = withContext(Dispatchers.IO) {
                listOf("unkernel-license", "xterm-license", "fit-license", "unkernel-notices").joinToString("\n\n") { name ->
                    context.assets.open("unkernel/$name.txt").bufferedReader().use { it.readText() }
                }
            }
        }
        AlertDialog(onDismissRequest = { licenses = false },
            title = { Text(stringResource(R.string.licenses_label)) },
            text = { Text(notices, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton(onClick = { licenses = false }) { Text(stringResource(R.string.close_label)) }
            })
    }
}

@Composable
internal fun UnkernelLaunch(owner: UnkernelOwner, start: () -> Unit) {
    val state = owner.state
    val ready = state == UnkernelImage.State.Ready
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainer) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(painterResource(R.drawable.ic_guest_vm), null, Modifier.size(36.dp), tint = colors.primary)
                    Text(ltr("Alpine Linux 3.24"), style = MaterialTheme.typography.headlineSmall)
                    Text(stringResource(R.string.unkernel_summary), color = colors.onSurfaceVariant)
                    Text(stringResource(R.string.unkernel_backup_notice), style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant)
                    var showDetails by remember { mutableStateOf(false) }
                    TextButton(onClick = { showDetails = !showDetails }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                        Text(stringResource(R.string.pick_runtime_details))
                        Spacer(Modifier.width(6.dp))
                        Icon(painterResource(if (showDetails) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down),
                            null, Modifier.size(16.dp))
                    }
                    if (showDetails) Text(ltr("aarch64  ·  unkernel " + UnkernelImage.version),
                        style = MaterialTheme.typography.labelMedium, color = colors.primary)
                }
            }
            Row(Modifier.fillMaxWidth().toggleable(value = owner.packages, enabled = !owner.installing,
                role = Role.Switch, onValueChange = { owner.packages = it }).padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.unkernel_packages), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.unkernel_packages_hint), style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant)
                }
                Switch(owner.packages, onCheckedChange = null, enabled = !owner.installing)
            }
            if (owner.error != 0) Text(stringResource(owner.error), color = colors.error)
            when {
                state == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                owner.installing -> {
                    if (ready) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else LinearProgressIndicator(progress = { owner.progress }, modifier = Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(if (ready) R.string.unkernel_verifying else R.string.unkernel_installing),
                            Modifier.weight(1f))
                        TextButton(onClick = owner::cancel) { Text(stringResource(R.string.cancel_label)) }
                    }
                }
                else -> {
                    val action = when (state) {
                        UnkernelImage.State.Ready -> R.string.unkernel_start
                        UnkernelImage.State.Update -> R.string.unkernel_update
                        UnkernelImage.State.Repair -> R.string.unkernel_repair
                        UnkernelImage.State.Missing -> R.string.unkernel_install
                    }
                    Button(onClick = start, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
                        Icon(painterResource(if (ready) R.drawable.ic_terminal else R.drawable.ic_download), null)
                        Spacer(Modifier.width(10.dp))
                        Text(stringResource(action))
                    }
                }
            }
            Text(stringResource(if (ready) R.string.unkernel_updates else R.string.unkernel_download),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}
