// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect

internal enum class NotificationRoute { Request, Settings }

internal fun notificationRoute(api: Int, enabled: Boolean, requested: Boolean) =
    if (api >= 33 && !enabled && !requested) NotificationRoute.Request else NotificationRoute.Settings

/** No permission sheet in the typing path, and no retry loop after denial. */
@Composable
internal fun SessionNotifications(failed: () -> Unit) {
    val context = LocalContext.current
    fun allowed() = context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true
    var enabled by remember { mutableStateOf(allowed()) }
    var requested by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        enabled = allowed()
    }
    LifecycleResumeEffect(context) {
        enabled = allowed()
        onPauseOrDispose {}
    }
    val route = notificationRoute(Build.VERSION.SDK_INT, enabled, requested)
    DeviceAction(R.drawable.ic_bell, R.string.link_notification_label, when {
        enabled -> R.string.link_notification_edit
        route == NotificationRoute.Request -> R.string.link_notification_offer
        else -> R.string.link_notification_disabled
    }) {
        runCatching {
            if (Build.VERSION.SDK_INT >= 33 && route == NotificationRoute.Request) {
                requested = true
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
            }
        }.onFailure { failed() }
    }
}
