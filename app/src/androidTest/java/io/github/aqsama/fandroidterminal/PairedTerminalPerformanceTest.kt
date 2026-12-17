// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import androidx.test.filters.SdkSuppress
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.github.aqsama.fandroidterminal.runtime.ExecutionMode
import io.github.aqsama.fandroidterminal.sessions.SessionStatus
import io.github.aqsama.fandroidterminal.sessions.TerminalService
import io.github.aqsama.fandroidterminal.sessions.TerminalSession
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test

/** See tests/perf. No Compose test clock, production hooks, fake sessions or shell-side input. */
@SdkSuppress(minSdkVersion = 31)
class PairedTerminalPerformanceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private var imeReopens = 0
    private lateinit var owner: TerminalService
    private val window get() = activity.window
    private val decor get() = window.decorView
    private val samples = JSONObject()
    private val frames = JSONObject()
    private val stages = JSONObject()
    private val worker = HandlerThread("FrameSampler")
    private val callbacks by lazy { Handler(worker.looper) }

    @Test fun pairedTerminal() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("pairedTerminal") == "disposable-ci")
        check(Build.VERSION.SDK_INT == 35 && Build.SUPPORTED_ABIS.first() == "x86_64")
        val app = instrumentation.targetContext
        check(app.packageName == "io.github.aqsama.fandroidterminal.debug")
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                owner = (service as TerminalService.LocalBinder).service
            }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity = it }
            check(app.bindService(Intent(app, TerminalService::class.java), connection, Context.BIND_AUTO_CREATE))
            worker.start()
            try {
                // Both revisions use the real launcher. Newer builds require the visible
                // Runbook action; the baseline opens its first shell without a tap.
                await("focused launch surface") {
                    ::owner.isInitialized && decor.hasWindowFocus() &&
                        (find("runbook-terminal") != null || find("terminal-viewport") != null)
                }
                main { find("runbook-terminal") }?.let { entry ->
                    check(owner.sessions.sessions.value.isEmpty()) { "Unexpected automatic session on Runbook" }
                    tap(entry)
                    await("leaving Runbook") { find("runbook-terminal") == null }
                }
                await("focused Android shell") {
                    ::owner.isInitialized && decor.hasWindowFocus() &&
                        owner.sessions.sessions.value.singleOrNull()?.status?.value == SessionStatus.Running &&
                        find("terminal-viewport") != null
                }
                check(main { decor.isHardwareAccelerated }) {
                    "Not measured: frame-commit callbacks require a hardware-rendered window"
                }
                val first = owner.sessions.sessions.value.single()
                main { decor.viewTreeObserver.addOnPreDrawListener(observer) }
                try {
                    val started = System.nanoTime()
                    prepare(first, green = true)
                    observe(started, green = true)
                    val second = sessions(first)
                    typing(second)
                } finally {
                    main { decor.viewTreeObserver.removeOnPreDrawListener(observer) }
                }
                val result = JSONObject().put("samples_ns", samples).put("frames_ns", frames)
                    .put("frame_stages_ns", stages)
                    .put("refresh_hz", main { decor.display.refreshRate })
                    .put("sdk", Build.VERSION.SDK_INT).put("abi", Build.SUPPORTED_ABIS.first())
                    .put("ctrl_tab_ime_reopens", imeReopens)
                File(app.filesDir, "paired-terminal.json").writeText(result.toString())
            } finally {
                app.unbindService(connection)
                worker.quitSafely()
            }
        }
    }

    // Paint an unmistakable marker through the shell, not through the emulator API. Keep
    // canonical PTY echo on and the blinking cursor off. A typed x advances the coloured
    // right edge by one cell; nothing is executed on the measured typing path.
    // Use coloured foreground GLYPHS. A coloured background can extend to the
    // final column during IME resize, hiding every following echo from the probe.
    private fun prepare(session: TerminalSession, green: Boolean) {
        check(session.mode == ExecutionMode.Android && session.environmentId == null)
        val rgb = if (green) "0;255;0" else "255;0;255"
        main {
            session.emulator.pasteText(
                "stty echo icanon; printf '\\033[?25l\\033[2J\\033[H\\033[38;2;" +
                    rgb + "m########'; IFS= read -r line; printf '\\nhttps://t.invalid/%d\\n' \"\${#line}\"\r"
            )
        }
    }

    private fun sessions(first: TerminalSession): TerminalSession {
        lateinit var second: TerminalSession
        repeat(11) { i ->
            val button = main { find("new-session") } ?: target("new-session", activity.getString(R.string.new_session))
            val start = tap(button)
            await("second Android shell") {
                val current = owner.sessions.sessions.value
                current.size == 2 && current.last().status.value == SessionStatus.Running
            }
            second = owner.sessions.sessions.value.last()
            prepare(second, green = false)
            val visible = observe(start, green = false)
            if (i > 0) sample("new_shell", visible.time - start)
            SystemClock.sleep(300)
            if (i < 10) {
                val removed = System.nanoTime()
                main { owner.sessions.remove(second.id) }
                observe(removed, green = true)
                SystemClock.sleep(300)
            }
        }
        // Two live service-owned sessions. A selected tab alone is not a successful switch.
        val workspace = main { ViewModelProvider(activity)[WorkspaceState::class.java] }
        fun switch(session: TerminalSession): Long {
            val label = activity.getString(R.string.session_tab_a11y, session.title, activity.getString(R.string.android_shell))
            val button = target("session-" + session.id, label)
            return tap(button)
        }
        repeat(22) { i ->
            val session = if (i % 2 == 0) first else second
            val start = switch(session)
            val visible = observe(start, green = session === first)
            check(main { workspace.selectedSessionId == session.id })
            if (i >= 2) sample("switch", visible.time - start)
            SystemClock.sleep(250)
        }
        observing = false
        profile("switch") {
            repeat(20) { i ->
                val session = if (i % 2 == 0) first else second
                switch(session)
                SystemClock.sleep(300)
                await("correct service session after switch") { workspace.selectedSessionId == session.id }
            }
        }
        check(owner.sessions.sessions.value == listOf(first, second))
        check(first.status.value == SessionStatus.Running && second.status.value == SessionStatus.Running)
        return second
    }

    private fun typing(session: TerminalSession) {
        fun ime(show: Boolean) {
            if (show) tap(target("terminal-viewport")) else instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await("IME visible=$show") { decor.rootWindowInsets.isVisible(WindowInsets.Type.ime()) == show }
            SystemClock.sleep(450) // let the actual IME animation finish; avoid double taps
        }
        observing = false
        ime(true)
        ime(false)
        profile("ime") { repeat(5) { ime(true); ime(false) } }
        ime(true)
        observing = true
        repeat(12) { i ->
            // The same Android editor shortcut on both revisions, independent of tab layout.
            await("focused Ctrl+Tab editor") { decor.findFocus()?.onCheckIsTextEditor() == true }
            val start = System.nanoTime()
            main {
                val target = checkNotNull(decor.findFocus())
                val down = SystemClock.uptimeMillis()
                for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                    val event = KeyEvent(down, SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_TAB, 0,
                        KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
                    val handled = target.dispatchKeyEvent(event)
                    if (action == KeyEvent.ACTION_DOWN) check(handled) { "Ctrl+Tab not handled" }
                }
            }
            val visible = observe(start, green = i % 2 == 0)
            if (i >= 2) sample("ctrl_tab", visible.time - start)
            SystemClock.sleep(450)
            if (!main { decor.rootWindowInsets.isVisible(WindowInsets.Type.ime()) }) {
                imeReopens++
                ime(true)
            }
        }
        val editor = main { checkNotNull(decor.findFocus()).also { check(it.onCheckIsTextEditor()) } }
        val input = main { checkNotNull(editor.onCreateInputConnection(EditorInfo())) }
        check(session.emulator.dimensions.columns >= 35)
        var edge = readPixels(green = false).edge
        check(edge in 1 until bitmap.width / 2) { "Unusable initial foreground edge: $edge" }
        repeat(24) { i ->
            val hardware = i % 2 == 0
            val start = System.nanoTime()
            if (hardware) instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_X)
            else main { check(input.commitText("x", 1)) }
            val visible = observe(start, green = false, previousEdge = edge)
            edge = visible.edge
            if (i >= 4) {
                sample(if (hardware) "hardware_key" else "ime_commit", visible.time - start)
                sample("readback", visible.copy)
            }
            SystemClock.sleep(85)
        }
        // Measure frame deadlines separately: no PixelCopy, frame probes or idle waits per key.
        observing = false
        profile("typing") {
            val start = System.nanoTime()
            repeat(120) {
                main { check(input.commitText("x", 1)) }
                SystemClock.sleep(12)
            }
            sample("burst_120", System.nanoTime() - start)
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
        await("exactly 24 isolated and 120 burst inputs delivered to the original shell") {
            session.emulator.getUrls().any { it.url == "https://t.invalid/144" }
        }
        check(main { editor.hasFocus() && decor.rootWindowInsets.isVisible(WindowInsets.Type.ime()) })
        ime(false)
    }

    /** Keep every valid app-window frame and the separate metrics-listener loss counter. */
    private fun profile(name: String, block: () -> Unit) {
        val records = ConcurrentLinkedQueue<LongArray>()
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, lost ->
            records.add(longArrayOf(metrics.getMetric(FrameMetrics.TOTAL_DURATION),
                metrics.getMetric(FrameMetrics.DEADLINE), lost.toLong(),
                metrics.getMetric(FrameMetrics.INPUT_HANDLING_DURATION),
                metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION),
                metrics.getMetric(FrameMetrics.DRAW_DURATION),
                metrics.getMetric(FrameMetrics.SYNC_DURATION),
                metrics.getMetric(FrameMetrics.GPU_DURATION)))
        }
        main { window.addOnFrameMetricsAvailableListener(listener, callbacks) }
        try {
            block()
            SystemClock.sleep(300)
        } finally {
            main { window.removeOnFrameMetricsAvailableListener(listener) }
        }
        check(records.isNotEmpty()) { "No frame metrics: $name" }
        // Preserve the historic three-column rows. Freeze a single sequence so
        // optional per-stage diagnostics are always paired with those exact rows.
        val snapshot = records.toList()
        frames.put(name, JSONArray(snapshot.map { JSONArray(it.take(3)) }))
        stages.put(name, JSONArray(snapshot.map { JSONArray(it.drop(3)) }))
    }

    private fun sample(name: String, ns: Long) {
        val list = samples.optJSONArray(name) ?: JSONArray().also { samples.put(name, it) }
        list.put(ns)
    }

    @Volatile private var observing = true
    private val commits = LinkedBlockingQueue<Long>()
    private val observer = ViewTreeObserver.OnPreDrawListener {
        if (observing) decor.viewTreeObserver.registerFrameCommitCallback { commits.offer(System.nanoTime()) }
        true
    }
    private data class Readback(val edge: Int, val time: Long, val copy: Long)

    /** A commit is not necessarily the expected frame. Confirm the rendered pixels, and
     * conservatively timestamp readback completion, not a potentially earlier callback. */
    private fun observe(start: Long, green: Boolean, previousEdge: Int = 0): Readback {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        while (System.nanoTime() < end) {
            val commit = commits.poll(end - System.nanoTime(), TimeUnit.NANOSECONDS) ?: break
            if (commit < start) continue
            val probe = readPixels(green)
            if (probe.edge > previousEdge + 2) return probe
        }
        error("No committed ${if (green) "first" else "second"} terminal marker beyond column $previousEdge")
    }

    private val bitmap by lazy { Bitmap.createBitmap(576, 768, Bitmap.Config.ARGB_8888) }
    private val pixels = IntArray(576 * 768)
    private fun readPixels(green: Boolean): Readback {
        val done = LinkedBlockingQueue<Long>()
        val start = System.nanoTime()
        PixelCopy.request(window, bitmap, { code ->
            done.offer(if (code == PixelCopy.SUCCESS) System.nanoTime() else -1L)
        }, callbacks)
        val time = checkNotNull(done.poll(3, TimeUnit.SECONDS))
        check(time > start) { "PixelCopy failed" }
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val hits = IntArray(bitmap.width)
        for (i in pixels.indices) {
            val pixel = pixels[i]
            val r = pixel shr 16 and 255
            val g = pixel shr 8 and 255
            val b = pixel and 255
            // The glyphs are antialiased. Count chroma rather than near-perfect primaries.
            val matches = if (green) g >= 150 && g - maxOf(r, b) >= 105
                else minOf(r, b) >= 150 && minOf(r, b) - g >= 105 && kotlin.math.abs(r - b) < 48
            if (matches) hits[i % bitmap.width]++
        }
        val edge = if (hits.count { it >= 2 } >= 16) hits.indexOfLast { it >= 2 } else -1
        return Readback(edge, time, time - start)
    }

    // Read semantics on the real UI thread only to locate targets. Inject touch events
    // through Android, outside the lookup. No performClick shortcut or test-controlled clock.
    private fun View.rootForTest(): RootForTest? {
        if (this is RootForTest) return this
        if (this is ViewGroup) for (i in 0 until childCount) getChildAt(i).rootForTest()?.let { return it }
        return null
    }

    private fun find(tag: String, label: String? = null): Rect? {
        fun match(node: SemanticsNode): Rect? {
            val config = node.config
            if (config.getOrNull(SemanticsProperties.TestTag) == tag ||
                (label != null && config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true)) {
                return node.boundsInWindow.takeUnless { it.isEmpty }
            }
            return node.children.firstNotNullOfOrNull(::match)
        }
        return decor.rootForTest()?.semanticsOwner?.unmergedRootSemanticsNode?.let(::match)
    }

    private fun target(tag: String, label: String? = null): Rect {
        var bounds: Rect? = null
        await("target $tag") { bounds = find(tag, label); bounds != null }
        return checkNotNull(bounds)
    }

    private fun tap(rect: Rect): Long {
        val center = rect.center
        val down = SystemClock.uptimeMillis()
        val start = System.nanoTime()
        for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, center.x, center.y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { check(instrumentation.uiAutomation.injectInputEvent(event, false)) }
            finally { event.recycle() }
        }
        return start
    }

    private fun await(description: String, ready: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 10_000
        while (!main(ready)) {
            check(SystemClock.uptimeMillis() < end) {
                val state = main {
                    val awake = activity.getSystemService(android.os.PowerManager::class.java)?.isInteractive
                    val focused = decor.hasWindowFocus()
                    val entry = find("runbook-terminal") != null || find("terminal-viewport") != null
                    "interactive=$awake, focus=$focused, bound=${::owner.isInitialized}, launchUi=$entry"
                }
                "Timed out waiting for $description ($state)"
            }
            SystemClock.sleep(5)
        }
    }

    private fun <T> main(block: () -> T): T {
        val task = FutureTask { block() }
        instrumentation.runOnMainSync(task)
        return task.get()
    }
}
