// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.aqsama.fandroidterminal.runtime.ExecutionMode
import io.github.aqsama.fandroidterminal.runtime.SharedWorkspace
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine

/** Foreground starts, bound clients, and service-owned work are independent lifetimes. */
class TerminalService : Service() {
    inner class LocalBinder : Binder() { val service: TerminalService get() = this@TerminalService }
    private val binder = LocalBinder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    lateinit var sessions: SessionManager
        private set
    lateinit var environments: EnvironmentManager
        private set

    /** Invalidates pending UI requests when Close all wins during a provider prompt. */
    private val epoch = MutableStateFlow(0L)
    val launchEpoch: kotlinx.coroutines.flow.StateFlow<Long> get() = epoch
    val launchGeneration: Long get() = epoch.value
    private val launches = LinkedHashSet<Job>()
    private val pendingLaunches = MutableStateFlow(0)
    private var initialSessionRequested = false
    private var foregroundStart: Int? = null
    private var published: ServiceWork? = null
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }

    /** One automatic startup per service; a manual launch can win while a spec is resolving. */
    fun initializeSession(environmentId: String?) {
        if (initialSessionRequested || sessions.sessions.value.isNotEmpty()) return
        initialSessionRequested = true
        try {
            if (foregroundStart == null) ensureStarted(this)
            launchSession(environmentId, onlyIfEmpty = true)
        } catch (error: Exception) {
            environments.reportError(error.message ?: "Could not start the terminal service")
        }
    }

    override fun onCreate() {
        super.onCreate()
        sessions = SessionManager(applicationContext)
        environments = EnvironmentManager(applicationContext, scope)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Terminal sessions", NotificationManager.IMPORTANCE_LOW))
        scope.launch {
            combine(sessions.sessions, pendingLaunches, environments.progress, environments.packageBatchRunning) { _, _, _, _ -> Unit }
                .collect { reconcileForeground() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // Never cancel an install/restore/package mutation when closing terminals.
            if (foregroundStart != null) foregroundStart = startId
            epoch.value++
            launches.toList().forEach { it.cancel() }
            sessions.close()
            if (foregroundStart == null && currentWork().canReleaseForeground) stopSelfResult(startId)
            reconcileForeground()
            return START_NOT_STICKY
        }

        // A startForegroundService request must be promoted synchronously, including
        // when nothing will launch (e.g. a delayed or redelivered null intent).
        foregroundStart = startId
        val state = currentWork()
        ServiceCompat.startForeground(this, NOTIFICATION, notification(state),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
        published = state
        if (intent?.action == ACTION_NEW) launchSession(null, onlyIfEmpty = false)
        // Let other visible controllers finish the current turn and expose their work.
        scope.launch { yield(); reconcileForeground() }
        return START_NOT_STICKY
    }

    private fun launchSession(environmentId: String?, onlyIfEmpty: Boolean) {
        if (!currentWork().canQueueSession) return
        val request = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val app = applicationContext
                val specification = if (environmentId == null) {
                    ExecutionAccess(app).androidSpec(ExecutionMode.Android, SharedWorkspace(app))
                } else environments.specification(environmentId)
                if (onlyIfEmpty && sessions.sessions.value.isNotEmpty()) return@launch
                if (environmentId != null) {
                    check(environments.canLaunch(environmentId)) { "The startup environment is busy or unavailable. Open it again when ready." }
                }
                sessions.create(environmentId, if (environmentId == null) "Shell" else "Terminal", specification)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                environments.reportError(error.message ?: "Session launch failed")
            } finally {
                launches.remove(coroutineContext.job)
                pendingLaunches.value = launches.size
            }
        }
        launches.add(request)
        pendingLaunches.value = launches.size
        request.start()
    }

    private fun currentWork() = ServiceWork(
        sessions = sessions.sessions.value.size,
        launching = pendingLaunches.value,
        // Review is idle UI state, not a long-running transfer. The Activity binding holds
        // the plan while visible; onDestroy cleans it up if the task is discarded.
        operation = environments.progress.value.isNotEmpty() || environments.packageBatchRunning.value,
    )

    private fun reconcileForeground() {
        val startId = foregroundStart ?: return
        // Read current values rather than a potentially stale combination of several flows.
        val state = currentWork()
        if (state.canReleaseForeground) {
            // A more recent start might have been queued by Android. Do not demote it.
            if (stopSelfResult(startId)) {
                foregroundStart = null
                published = null
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            }
        } else if (state != published) {
            published = state
            notifications.notify(NOTIFICATION, notification(state))
        }
    }

    private fun notification(state: ServiceWork): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentTitle(applicationInfo.loadLabel(packageManager))
            .setContentText(when {
                state.operation -> "Linux environment operation in progress"
                state.launching > 0 -> "Opening terminal…"
                else -> "${state.sessions} open terminal sessions"
            })
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
        packageManager.getLaunchIntentForPackage(packageName)?.let { open ->
            builder.setContentIntent(PendingIntent.getActivity(this, 0, open, flags))
        }
        if (state.sessions > 0 || state.launching > 0) {
            val close = Intent(this, TerminalService::class.java).setAction(ACTION_STOP)
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Close all sessions",
                PendingIntent.getService(this, 1, close, flags))
        }
        return builder.build()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        // The restore owns staged files even when there are no terminals. Release it
        // independently of the session collection and any cancelled operation job.
        foregroundStart = null
        epoch.value++
        environments.closePreparedRestore()
        scope.cancel()
        launches.clear()
        sessions.close()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "terminal_sessions"
        private const val NOTIFICATION = 100
        private const val ACTION_NEW = "terminal.NEW"
        private const val ACTION_STOP = "terminal.STOP"

        fun ensureStarted(context: Context) = start(context, null)
        fun newSession(context: Context) = start(context, ACTION_NEW)

        private fun start(context: Context, action: String?) {
            ContextCompat.startForegroundService(context, Intent(context, TerminalService::class.java).setAction(action))
        }
    }
}
