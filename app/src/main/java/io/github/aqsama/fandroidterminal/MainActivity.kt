// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModelProvider
import io.github.aqsama.fandroidterminal.designsystem.TerminalTheme
import io.github.aqsama.fandroidterminal.sessions.TerminalService
import io.github.aqsama.fandroidterminal.terminal.TerminalSchemes

class MainActivity : ComponentActivity() {
    private lateinit var workspace: WorkspaceState
    private var service by mutableStateOf<TerminalService?>(null)
    private var bindingFailed by mutableStateOf(false)
    private var connection: ServiceConnection? = null
    private var retryAfterBindingDeath = true
    private var destroyed = false
    private val handler = Handler(Looper.getMainLooper())
    private val reconnect = Runnable { connect() }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        workspace = ViewModelProvider(this)[WorkspaceState::class.java]
        val preferences = workspace.preferences(this)
        setContent {
            val dark = when (preferences.appTheme) {
                AppTheme.Dark -> true
                AppTheme.Light -> false
                AppTheme.System -> isSystemInDarkTheme()
            }
            val seed = if (preferences.accentSource == AccentSource.Terminal) {
                Color(TerminalSchemes.get(preferences.palette).ansi[4])
            } else null
            TerminalTheme(dark, preferences.accentHue, preferences.accentChroma,
                preferences.trueBlack, preferences.accentSource == AccentSource.Wallpaper,
                if (seed != null) "TonalSpot" else preferences.paletteStyle, seed) {
                // Keep the application composed while reconnecting. Navigation and the
                // activity result registry must not inherit a different identity.
                Box(Modifier.fillMaxSize()) { TerminalApp(service, workspace, preferences) }
                if (bindingFailed) {
                    AlertDialog(onDismissRequest = { bindingFailed = false },
                        text = { Text(stringResource(R.string.status_failed, stringResource(R.string.terminal_label))) },
                        confirmButton = { TextButton(onClick = {
                            retryAfterBindingDeath = true
                            connect()
                        }) { Text(stringResource(R.string.retry_label)) } })
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            workspace.markNotificationPrompted()
        ) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onStart() {
        super.onStart()
        retryAfterBindingDeath = true
        // Merely displaying a workspace is a bound client, not foreground work.
        // TerminalService promotes itself when an actual launch/operation is requested.
        connect()
    }

    private fun connect() {
        if (destroyed || connection != null) return
        bindingFailed = false
        val next = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (connection !== this || destroyed) return
                val owner = (binder as? TerminalService.LocalBinder)?.service
                if (owner == null) {
                    invalidate(this, retry = false)
                    return
                }
                workspace.bindServiceGeneration(owner.sessions.generation, owner.sessions.sessions.value.map { it.id }.toSet())
                service = owner
                bindingFailed = false
                retryAfterBindingDeath = true
            }

            override fun onServiceDisconnected(name: ComponentName) {
                // Android can reconnect this still-registered binding automatically.
                if (connection === this) service = null
            }

            override fun onBindingDied(name: ComponentName) = invalidate(this, retry = true)
            override fun onNullBinding(name: ComponentName) = invalidate(this, retry = false)
        }
        connection = next
        val bound = try {
            bindService(Intent(this, TerminalService::class.java), next, Context.BIND_AUTO_CREATE)
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
        if (!bound) invalidate(next, retry = false)
    }

    private fun invalidate(dead: ServiceConnection, retry: Boolean) {
        if (connection !== dead) return
        releaseConnection()
        if (retry && retryAfterBindingDeath && !destroyed) {
            retryAfterBindingDeath = false
            handler.post(reconnect)
        } else bindingFailed = true
    }

    private fun releaseConnection() {
        val previous = connection
        connection = null
        service = null
        if (previous != null) {
            try { unbindService(previous) } catch (_: IllegalArgumentException) {
                // A false/failed bind may not register a connection.
            }
        }
    }

    override fun onDestroy() {
        // SAF can stop but not destroy this Activity. Retain its binding until destruction
        // so a picker result can still reach the same service-owned operation scope.
        destroyed = true
        handler.removeCallbacks(reconnect)
        releaseConnection()
        super.onDestroy()
    }
}
