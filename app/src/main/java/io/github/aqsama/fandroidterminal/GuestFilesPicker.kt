// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.aqsama.fandroidterminal.runtime.linux.GuestDocumentId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Files

internal class GuestPickers(
    val importFile: () -> Unit, val export: (FileForm) -> Unit, val external: () -> Unit,
    val copyDraftToAndroid: (LiveDraftCopySource) -> Unit,
)

/** Registrations stay mounted through live/read-only transitions. A result is one-shot,
 * tied to its original guest, service generation, path and direction, not the current row. */
@Composable
internal fun guestPickers(files: GuestFileWork, active: Boolean): GuestPickers {
    val context = LocalContext.current
    val service = files.service
    val state = files.state
    val id = files.id
    val resolver = context.applicationContext.contentResolver
    val authority = context.packageName + ".documents"
    val scope = rememberCoroutineScope()
    val unavailable = stringResource(R.string.external_browser_unavailable)
    fun failed() { state.problem = unavailable }
    fun request(path: String) = FilePicker(id, service.sessions.generation, service.launchGeneration, path)
    fun consume(external: Boolean = false, export: Boolean = false): FilePicker? {
        val pending = state.picker ?: return null
        if (external != pending.external || export != (pending.entry != null)) return null
        state.picker = null
        if (!pending.matches(service, id)) { failed(); return null }
        return pending
    }
    fun launch(picker: FilePicker, action: () -> Unit) {
        if (state.androidCopy != null) return
        state.picker = picker
        try { action() }
        catch (_: Exception) { state.picker = null; failed() }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val pending = consume() ?: return@rememberLauncherForActivityResult
        if (uri != null) {
            if (uri.scheme != "content" || uri.authority == authority) failed()
            else state.form = FileForm(FileCommand.Import, pending.path, uri = uri)
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val pending = consume(export = true) ?: return@rememberLauncherForActivityResult
        if (uri != null) {
            if (uri.scheme != "content" || uri.authority == authority) failed()
            else files.submit(R.string.export_file, success = R.string.ff_exported) { guest ->
                guest.requireRow(pending.path, requireNotNull(pending.entry))
                require(Files.isRegularFile(guest.resolve(pending.path)))
                requireNotNull(resolver.openOutputStream(uri, "wt")).use { guest.export(pending.path, it) }
            }
        }
    }
    val fallback = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val pending = consume(external = true) ?: return@rememberLauncherForActivityResult
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val uri = result.data?.data ?: return@rememberLauncherForActivityResult
        if (uri.scheme != "content") { failed(); return@rememberLauncherForActivityResult }
        scope.launch {
            try {
                val type = result.data?.type ?: withContext(Dispatchers.IO) { resolver.getType(uri) } ?: "application/octet-stream"
                if (pending.matches(service, id) && service.sessions.sessions.value.none { it.environmentId == id }) {
                    context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                } else failed()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { failed() }
        }
    }

    fun browse() {
        val pending = request(files.draft.directory).copy(external = true)
        var document = ""
        files.submit(R.string.open_external_browser, completed = {
            if (scope.isActive && pending.matches(service, id) && service.sessions.sessions.value.none { it.environmentId == id }) {
                val tree = DocumentsContract.buildTreeDocumentUri(authority, document)
                val uri = DocumentsContract.buildDocumentUriUsingTree(tree, document)
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, DocumentsContract.Document.MIME_TYPE_DIR)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION))
                } catch (_: android.content.ActivityNotFoundException) {
                    launch(pending) {
                        fallback.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(authority, document)))
                    }
                } catch (_: Exception) { failed() }
            }
        }) { guest ->
            require(Files.isDirectory(guest.resolve(pending.path)))
            document = GuestDocumentId.parse("$id:" + guest.canonicalPath(pending.path)).id
        }
    }
    return GuestPickers(
        importFile = { launch(request(files.draft.directory)) { importer.launch(arrayOf("*/*")) } },
        export = { selected ->
            val entry = requireNotNull(selected.entry)
            launch(request(selected.path).copy(entry = entry)) { exporter.launch(entry.name) }
        },
        external = ::browse,
        copyDraftToAndroid = rememberDraftAndroidCopy(files, active),
    )
}
