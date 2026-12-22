// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Never opens a camera, requests permission at startup, or leaves our torch on in the background. */
@Composable
internal fun DeviceTorch(notify: (Int) -> Unit) {
    val context = LocalContext.current
    val supported = remember(context) { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH) }
    if (!supported) {
        DeviceAction(R.drawable.ic_tools, R.string.device_torch, R.string.device_no_torch, enabled = false) {}
        return
    }
    var granted by remember { mutableStateOf(false) }
    var denied by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        granted = allowed
        denied = !allowed
    }
    LifecycleResumeEffect(context) {
        granted = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (granted) denied = false
        onPauseOrDispose {}
    }
    if (!granted) {
        DeviceAction(
            R.drawable.ic_tools, R.string.device_torch,
            if (denied) R.string.device_torch_denied else R.string.device_torch_allow,
        ) {
            runCatching {
                if (denied) context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
                else permission.launch(Manifest.permission.CAMERA)
            }.onFailure { notify(R.string.device_panel_failed) }
        }
        return
    }
    val manager = remember(context) { context.getSystemService(CameraManager::class.java) }
    var retry by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var id by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(manager, retry) {
        loading = true
        id = withContext(Dispatchers.IO) {
            runCatching {
                manager?.cameraIdList?.firstOrNull { camera ->
                    val info = manager.getCameraCharacteristics(camera)
                    info[CameraCharacteristics.FLASH_INFO_AVAILABLE] == true &&
                        info[CameraCharacteristics.LENS_FACING] == CameraCharacteristics.LENS_FACING_BACK
                }
            }.getOrNull()
        }
        loading = false
    }
    val camera = id
    if (loading || manager == null || camera == null) {
        DeviceAction(R.drawable.ic_tools, R.string.device_torch,
            if (loading) R.string.device_torch_loading else R.string.device_torch_retry, enabled = !loading) { retry++ }
        return
    }
    val lease = remember(manager, camera, retry) { TorchLease(manager, camera) }
    LifecycleResumeEffect(lease) {
        lease.start()
        onPauseOrDispose { lease.release() }
    }
    if (lease.failed) {
        DeviceAction(R.drawable.ic_tools, R.string.device_torch, R.string.device_torch_retry) { retry++ }
    } else {
        val status = lease.enabled
        SwitchRow(
            title = stringResource(R.string.device_torch),
            summary = stringResource(when {
                status == null -> R.string.device_torch_busy
                status && !lease.owned -> R.string.device_torch_external
                else -> R.string.device_torch_help
            }),
            checked = status == true,
            icon = R.drawable.ic_tools,
            enabled = status != null && (!status || lease.owned),
        ) { on -> if (!lease.set(on)) notify(R.string.device_torch_failed) }
    }
}

/** Main-thread callbacks update the switch when another camera client takes over. */
private class TorchLease(private val manager: CameraManager, private val camera: String) {
    var enabled by mutableStateOf<Boolean?>(null)
        private set
    var owned by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    private var current: CameraManager.TorchCallback? = null

    fun start() {
        failed = false
        val callback = object : CameraManager.TorchCallback() {
            override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                if (cameraId != camera || current !== this) return
                this@TorchLease.enabled = enabled
                if (!enabled) owned = false
            }

            override fun onTorchModeUnavailable(cameraId: String) {
                if (cameraId != camera || current !== this) return
                enabled = null
                owned = false
            }
        }
        current = callback
        try {
            manager.registerTorchCallback(callback, Handler(Looper.getMainLooper()))
        } catch (_: Exception) {
            current = null
            failed = true
        }
    }

    fun set(on: Boolean): Boolean {
        if (current == null || enabled == null || (enabled == true && !owned)) return false
        return try {
            manager.setTorchMode(camera, on)
            enabled = on
            owned = on
            true
        } catch (_: Exception) {
            false
        }
    }

    fun release() {
        val callback = current
        current = null
        if (owned) runCatching { manager.setTorchMode(camera, false) }
        if (callback != null) runCatching { manager.unregisterTorchCallback(callback) }
        owned = false
        enabled = null
    }
}
