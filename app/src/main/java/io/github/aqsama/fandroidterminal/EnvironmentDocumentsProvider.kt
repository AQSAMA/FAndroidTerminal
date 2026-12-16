// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.IBinder
import android.os.Looper
import android.os.OperationCanceledException
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import io.github.aqsama.fandroidterminal.runtime.linux.GuestDocumentId
import io.github.aqsama.fandroidterminal.runtime.linux.GuestFiles
import io.github.aqsama.fandroidterminal.sessions.TerminalService
import java.io.Closeable
import java.io.File
import java.io.FileNotFoundException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Read-only SAF bridge. Queries and copies go through the same service admission as Files.
 * Contract study: Android DocumentsProvider documentation and TermuxDocumentsProvider; original code.
 */
class EnvironmentDocumentsProvider : DocumentsProvider() {
    private val requests = Mutex()
    override fun onCreate() = true

    override fun queryRoots(projection: Array<out String>?): MatrixCursor = request { service ->
        val cursor = MatrixCursor(projection ?: ROOT_COLUMNS)
        service.environments.environments.value.filter { it.ready }.forEach { env ->
            cursor.addProjected { column ->
                when (column) {
                    Root.COLUMN_ROOT_ID -> env.id
                    Root.COLUMN_DOCUMENT_ID -> GuestDocumentId(env.id, "/").id
                    Root.COLUMN_TITLE -> env.name
                    Root.COLUMN_FLAGS -> Root.FLAG_SUPPORTS_IS_CHILD
                    Root.COLUMN_ICON -> R.drawable.ic_files
                    else -> null
                }
            }
        }
        cursor
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        val parent = GuestDocumentId.parse(parentDocumentId)
        val child = GuestDocumentId.parse(documentId)
        return parent.environment == child.environment && parent.path != child.path &&
            child.path.startsWith(parent.path.trimEnd('/') + "/")
    }

    override fun findDocumentPath(parentDocumentId: String?, childDocumentId: String) =
        access(childDocumentId) { _, child, _ ->
            val parent = parentDocumentId?.let(GuestDocumentId::parse)
            DocumentsContract.Path(child.environment.takeIf { parent == null }, child.ancestry(parent))
        }

    override fun queryDocument(documentId: String, projection: Array<out String>?) =
        access(documentId) { _, document, attributes ->
            MatrixCursor(projection ?: DOCUMENT_COLUMNS, 1).apply {
                include(document, attributes.isDirectory, attributes.size(), attributes.lastModifiedTime().toMillis())
            }
        }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?) =
        access(parentDocumentId) { guest, parent, attributes ->
            check(attributes.isDirectory)
            MatrixCursor(projection ?: DOCUMENT_COLUMNS).apply {
                val directory = guest.resolve(parent.path, false)
                guest.list(parent.path).forEach { entry ->
                    if (entry.link) return@forEach
                    val path = parent.path.trimEnd('/') + "/" + entry.name
                    if (path.length > 4096 || path.any(Char::isISOControl)) return@forEach
                    if (!entry.directory && !Files.isRegularFile(directory.resolve(entry.name), NOFOLLOW_LINKS)) return@forEach
                    include(GuestDocumentId(parent.environment, path), entry.directory, entry.bytes, entry.modified)
                }
            }
        }

    private fun MatrixCursor.include(doc: GuestDocumentId, directory: Boolean, size: Long, modified: Long) {
        val name = doc.path.substringAfterLast('/').ifEmpty { "/" }
        addProjected { column ->
            when (column) {
                Document.COLUMN_DOCUMENT_ID -> doc.id
                Document.COLUMN_DISPLAY_NAME -> name
                Document.COLUMN_MIME_TYPE -> if (directory) Document.MIME_TYPE_DIR else
                    MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                        ?: "application/octet-stream"
                Document.COLUMN_FLAGS -> 0
                Document.COLUMN_SIZE -> size.takeUnless { directory }
                Document.COLUMN_LAST_MODIFIED -> modified
                else -> null
            }
        }
    }

    private inline fun MatrixCursor.addProjected(value: (String) -> Any?) {
        val row = newRow()
        columnNames.forEach { row.add(value(it)) }
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("External browsing is read-only")
        signal?.throwIfCanceled()
        return access(documentId, signal) { guest, doc, attributes ->
            check(attributes.isRegularFile && attributes.size() <= SNAPSHOT_LIMIT) {
                "Select a regular file up to 64 MiB or export it from FAndroidTerminal"
            }
            // Open independent read/write offsets, then unlink before copying any user data.
            // An interrupted export cannot leave a populated snapshot in the cache.
            val snapshot = File.createTempFile("external-", ".snapshot", requireNotNull(context).cacheDir)
            var reader: ParcelFileDescriptor? = null
            try {
                snapshot.outputStream().use { output ->
                    reader = ParcelFileDescriptor.open(snapshot, ParcelFileDescriptor.MODE_READ_ONLY)
                    Files.delete(snapshot.toPath())
                    guest.export(doc.path, LimitedSnapshot(output, signal))
                }
                signal?.throwIfCanceled()
                requireNotNull(reader)
            } catch (failure: Throwable) {
                reader?.close()
                throw failure
            } finally {
                snapshot.delete()
            }
        }
    }

    private fun <T : Any> access(
        id: String,
        signal: CancellationSignal? = null,
        read: (GuestFiles, GuestDocumentId, BasicFileAttributes) -> T,
    ): T = request(signal) { service ->
        val document = GuestDocumentId.parse(id)
        val result = CompletableDeferred<T>()
        withContext(Dispatchers.Main) {
            val manager = service.environments
            check(manager.environments.value.any { it.id == document.environment && it.ready })
            var value: T? = null
            manager.fileOperation(document.environment, service.sessions, "Reading external document…", { failure ->
                if (failure == null && value != null) {
                    result.complete(requireNotNull(value))
                } else {
                    runCatching { (value as? Closeable)?.close() }
                    result.completeExceptionally(failure ?: FileNotFoundException())
                }
            }) { guest ->
                // GuestFiles normally follows guest links. SAF grants must not follow any component.
                var current = guest.resolve("/")
                for (segment in document.path.split('/')) {
                    signal?.throwIfCanceled()
                    if (segment.isEmpty()) continue
                    current = current.resolve(segment)
                    check(!Files.isSymbolicLink(current)) { "Browse links inside FAndroidTerminal" }
                }
                val attributes = Files.readAttributes(current, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                check(attributes.isDirectory || attributes.isRegularFile)
                value = read(guest, document, attributes)
            }
        }
        result.await()
    }

    private fun <T> request(signal: CancellationSignal? = null, work: suspend (TerminalService) -> T): T {
        // Service callbacks are delivered on Main. Never wait for them on that same looper.
        if (Looper.myLooper() == Looper.getMainLooper()) throw FileNotFoundException("Use a background thread")
        return try {
            runBlocking {
                requests.withLock {
                    signal?.throwIfCanceled()
                    bound(signal, work)
                }
            }
        } catch (cancelled: OperationCanceledException) {
            throw cancelled
        } catch (error: Exception) {
            throw FileNotFoundException(error.message).apply { initCause(error) }
        }
    }

    private suspend fun <T> bound(signal: CancellationSignal?, work: suspend (TerminalService) -> T): T {
        val app = requireNotNull(context)
        val connected = CompletableDeferred<TerminalService>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                val service = (binder as? TerminalService.LocalBinder)?.service
                if (service == null) onNullBinding(name) else connected.complete(service)
            }
            override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)
            override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
            override fun onServiceDisconnected(name: ComponentName) {
                connected.completeExceptionally(FileNotFoundException("Service disconnected"))
            }
        }
        check(app.bindService(Intent(app, TerminalService::class.java), connection, Context.BIND_AUTO_CREATE))
        try {
            val service = withTimeout(15_000) {
                while (!connected.isCompleted) { signal?.throwIfCanceled(); delay(25) }
                val instance = connected.await()
                while (!instance.environments.isLoaded) {
                    signal?.throwIfCanceled()
                    check(instance.environments.error.value == null) { "Environments could not be loaded" }
                    delay(25)
                }
                instance
            }
            signal?.throwIfCanceled()
            return work(service)
        } finally {
            app.unbindService(connection)
        }
    }

    private companion object {
        val ROOT_COLUMNS = arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_FLAGS, Root.COLUMN_ICON)
        val DOCUMENT_COLUMNS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_FLAGS, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        const val SNAPSHOT_LIMIT = 64L * 1024 * 1024
    }

    /** Enforce the limit while streaming too, independent of a previously observed file size. */
    internal class LimitedSnapshot(
        private val sink: OutputStream,
        private val signal: CancellationSignal?,
        private var remaining: Long = SNAPSHOT_LIMIT,
    ) : OutputStream() {
        private fun reserve(count: Int) {
            signal?.throwIfCanceled()
            check(count >= 0 && count <= remaining) { "Snapshot exceeds file size limit" }
            remaining -= count
        }

        override fun write(b: Int) { reserve(1); sink.write(b) }
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            reserve(length)
            sink.write(bytes, offset, length)
        }
    }
}
