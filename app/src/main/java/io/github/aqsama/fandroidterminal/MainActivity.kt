// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModelProvider
import io.github.aqsama.fandroidterminal.designsystem.TerminalTheme
import io.github.aqsama.fandroidterminal.sessions.TerminalService
import io.github.aqsama.fandroidterminal.terminal.TerminalSchemes

/** Only the window owns this binding. Drafts and session identity outlast the window. */
class MainActivity : ComponentActivity() {
    private lateinit var workspace: WorkspaceState
    private var attached by mutableStateOf<TerminalService?>(null)
    private var unavailable by mutableStateOf(false)
    private val handler = Handler(Looper.getMainLooper())
    private val link = WorkspaceLink<TerminalService, ServiceConnection>(
        register = ::register,
        unbind = ::unbindService,
        schedule = { callback ->
            val timer = Runnable(callback)
            handler.postDelayed(timer, 12_000L)
            val cancel: () -> Unit = { handler.removeCallbacks(timer) }
            cancel
        },
        state = { service, failed ->
            service?.sessions?.let { sessions ->
                workspace.bindServiceGeneration(sessions.generation, sessions.sessions.value.mapTo(hashSetOf()) { it.id })
            }
            attached = service
            unavailable = failed
        },
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        workspace = ViewModelProvider(this)[WorkspaceState::class.java]
        val preferences = workspace.preferences(this)
        // No system prompt on the path to a usable shell. Notification permission is
        // opt-in under Device; the service still posts the required FGS notification.
        setContent {
            WorkspaceTheme(preferences) {
                TerminalApp(attached, workspace, preferences, if (unavailable) link::retry else null)
            }
        }
    }

    // A hardware Back delivered to a terminal's native input connection must
    // use the same route stack as a system gesture. Let an open IME, modal
    // window or the system at the root handle its own Back instead.
    private var backDown: Int? = null
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.keyCode != android.view.KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)
        if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            val ime = androidx.core.view.ViewCompat.getRootWindowInsets(window.decorView)
                ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime())
            backDown = if (ime == false && hasWindowFocus() && onBackPressedDispatcher.hasEnabledCallbacks())
                event.deviceId else null
        }
        if (event.deviceId != backDown) return super.dispatchKeyEvent(event)
        if (event.action == android.view.KeyEvent.ACTION_UP) {
            backDown = null
            if (!event.isCanceled && hasWindowFocus() && onBackPressedDispatcher.hasEnabledCallbacks()) {
                onBackPressedDispatcher.onBackPressed()
            }
        }
        return true
    }

    private fun register(ticket: WorkspaceLink.Ticket<TerminalService>): WorkspaceLink.Registration<ServiceConnection> {
        val callback = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                val owner = (binder as? TerminalService.LocalBinder)?.service
                if (owner == null) ticket.failed(false) else ticket.ready(owner)
            }
            override fun onServiceDisconnected(name: ComponentName) = ticket.detached()
            override fun onBindingDied(name: ComponentName) = ticket.failed(true)
            override fun onNullBinding(name: ComponentName) = ticket.failed(false)
        }
        val bound = try {
            bindService(Intent(this, TerminalService::class.java), callback, Context.BIND_AUTO_CREATE)
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
        return WorkspaceLink.Registration(callback, bound)
    }

    override fun onStart() {
        super.onStart()
        link.foreground()
    }

    override fun onStop() {
        workspace.flushDraftRecovery()
        // A document picker can stop but not destroy us. Keep the binding so its
        // result is delivered to the original operation rather than a replacement.
        link.background()
        super.onStop()
    }

    override fun onDestroy() {
        link.close()
        super.onDestroy()
    }
}

@Composable
private fun WorkspaceTheme(preferences: Preferences, content: @Composable () -> Unit) {
    val dark = when (preferences.appTheme) {
        AppTheme.Dark -> true
        AppTheme.Light -> false
        AppTheme.System -> isSystemInDarkTheme()
    }
    val terminal = preferences.accentSource == AccentSource.Terminal
    val seed = if (terminal) Color(TerminalSchemes.get(preferences.palette).ansi[4]) else null
    TerminalTheme(dark, preferences.accentHue, preferences.accentChroma,
        preferences.trueBlack, preferences.accentSource == AccentSource.Wallpaper,
        if (terminal) "TonalSpot" else preferences.paletteStyle, seed, preferences.accentSource == AccentSource.Paper, content)
}
