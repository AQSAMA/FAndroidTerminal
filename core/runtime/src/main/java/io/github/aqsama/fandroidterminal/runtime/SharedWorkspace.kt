// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class WorkspaceGrant(val enabled: Boolean = false, val start: Boolean = false)
data class WorkspaceMount(val folder: File, val start: Boolean)
data class SharedWorkspaceStatus(val folder: File?, val permitted: Boolean, val ready: Boolean)

/**
 * Persistent integration for one Android recipient and one grant per Linux instance UUID.
 * It only prepares new sessions; it never changes the authority or mounts of a running session.
 */
class SharedWorkspace(context: Context) {
    private val app = context.applicationContext
    private val store by lazy { app.getSharedPreferences("shared-workspace", Context.MODE_PRIVATE) }

    suspend fun grants(environmentIds: Collection<String?>): Map<String?, WorkspaceGrant> = withContext(Dispatchers.IO) {
        val values = store.all
        environmentIds.associateWith { readWorkspaceGrant(values, it) }
    }

    suspend fun status(): SharedWorkspaceStatus = withContext(Dispatchers.IO) {
        val root = primaryRoot() ?: return@withContext SharedWorkspaceStatus(null, permitted = false, ready = false)
        val directory = WorkspaceDirectory(root)
        val permitted = permitted(root)
        val ready = permitted && mounted(root) && storageProbe { directory.open(create = false) } != null
        SharedWorkspaceStatus(directory.folder, permitted, ready)
    }

    suspend fun save(environmentId: String?, enabled: Boolean, start: Boolean) = withContext(Dispatchers.IO) {
        val recipient = requireNotNull(workspaceRecipient(environmentId)) { "Unknown environment" }
        // Disabling sharing must still work without the volume, the folder or the permission.
        if (enabled) requireReadyFolder()
        check(store.edit().putBoolean("$recipient.enabled", enabled)
            .putBoolean("$recipient.start", enabled && start).commit()) { "Could not save shared workspace settings" }
    }

    suspend fun create() = withContext(Dispatchers.IO) {
        val root = primaryRoot()
        check(root != null && permitted(root)) { "Allow shared storage access first" }
        check(mounted(root)) { "Primary shared storage is not writable" }
        checkNotNull(storageProbe { WorkspaceDirectory(root).open(create = true) }) { "Cannot create shared workspace" }
        Unit
    }

    /** Resolve the folder and its start flag from the same grant read. Permission is never cached. */
    suspend fun mountFor(environmentId: String?): WorkspaceMount? = withContext(Dispatchers.IO) {
        val grant = readWorkspaceGrant(store.all, environmentId)
        if (!grant.enabled) return@withContext null
        WorkspaceMount(requireReadyFolder(), grant.start)
    }

    private fun requireReadyFolder(): File {
        val root = primaryRoot()
        val folder = if (root != null && permitted(root) && mounted(root)) {
            storageProbe { WorkspaceDirectory(root).open(create = false) }
        } else null
        return checkNotNull(folder) {
            "Shared storage access was revoked or the folder is missing. Restore access in Working mode or disable sharing."
        }
    }

    @Suppress("DEPRECATION")
    private fun primaryRoot(): File? = storageProbe {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            app.getSystemService(StorageManager::class.java)?.primaryStorageVolume?.directory
        } else Environment.getExternalStorageDirectory()
    }

    @Suppress("DEPRECATION")
    private fun permitted(root: File): Boolean = storageProbe {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager(root)
        else app.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    } == true

    private fun mounted(root: File): Boolean =
        storageProbe { Environment.getExternalStorageState(root) } == Environment.MEDIA_MOUNTED
}

private inline fun <T> storageProbe(block: () -> T): T? = try {
    block()
} catch (_: IOException) {
    null
} catch (_: IllegalArgumentException) {
    null // The path is not on a currently valid storage volume.
} catch (_: IndexOutOfBoundsException) {
    null // Some Android builds index the first volume when none is mounted.
} catch (_: SecurityException) {
    null
} catch (_: IllegalStateException) {
    null
}

internal fun workspaceRecipient(id: String?): String? = when {
    id == null -> "android"
    id.length != 36 -> null
    else -> runCatching { UUID.fromString(id).toString() }.getOrNull()?.takeIf { it == id }
}

/** Preserve existing keys and read both flags atomically; a malformed value never gives access. */
internal fun readWorkspaceGrant(values: Map<String, *>, id: String?): WorkspaceGrant {
    val recipient = workspaceRecipient(id) ?: return WorkspaceGrant()
    val enabled = values["$recipient.enabled"] == true
    return WorkspaceGrant(enabled, enabled && values["$recipient.start"] == true)
}

/**
 * The volume path comes from Android, not from preferences or a guest. Treat the two app-specific
 * components beneath it as data: don't allow redirects, and never create anything on launch.
 * These checks are not a security boundary against device root racing Android filesystem calls.
 */
internal class WorkspaceDirectory(root: File) {
    private val base = root.toPath().toAbsolutePath().normalize()
    private val parent = base.resolve("FAndroidTerminal")
    private val shared = parent.resolve("shared")
    val folder: File get() = shared.toFile()

    fun open(create: Boolean): File {
        val realBase = base.toRealPath()
        check(Files.isDirectory(realBase)) { "Primary storage is not a directory" }
        val realParent = realBase.resolve("FAndroidTerminal")
        requireDirectory(parent, realParent, create)
        requireDirectory(shared, realParent.resolve("shared"), create)
        check(Files.isReadable(shared) && Files.isWritable(shared)) { "Shared workspace is not readable and writable" }
        return folder
    }

    private fun requireDirectory(path: Path, expected: Path, create: Boolean) {
        if (create) {
            try { Files.createDirectory(path) }
            catch (_: FileAlreadyExistsException) { /* Verify the existing path below. */ }
        }
        check(Files.isDirectory(path, NOFOLLOW_LINKS) && path.toRealPath() == expected) {
            "Shared workspace components must be real directories within primary storage"
        }
    }
}
