// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.*
import io.github.aqsama.fandroidterminal.designsystem.WorkspacePaletteStyles
import io.github.aqsama.fandroidterminal.runtime.QuickKeyLayout
import io.github.aqsama.fandroidterminal.runtime.linux.CliLauncher
import io.github.aqsama.fandroidterminal.terminal.TerminalFonts
import io.github.aqsama.fandroidterminal.terminal.TerminalSchemes
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

enum class AppTheme { System, Light, Dark }
enum class BellMode { Off, Vibrate, Flash }
enum class AccentSource { Paper, Terminal, Custom, Wallpaper }

internal const val DEFAULT_STARTUP = "Runbook"
internal val startupTargets = setOf(DEFAULT_STARTUP, "Android", "Sessions", "Environments")

internal fun validStartup(value: String) =
    value in startupTargets || runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)

/** Live workspace settings. Initial load and portable restore share one typed, non-destructive decoder. */
class Preferences(context: Context) {
    private val store = context.getSharedPreferences("workspace", Context.MODE_PRIVATE)
    private val launcherWrites = Mutex()
    private fun edit(block: SharedPreferences.Editor.() -> Unit) = store.edit().apply(block).apply()

    var appTheme by mutableStateOf(AppTheme.System); private set
    var accentSource by mutableStateOf(AccentSource.Paper); private set
    var accentHue by mutableIntStateOf(168); private set
    var accentChroma by mutableIntStateOf(65); private set
    var paletteStyle by mutableStateOf("TonalSpot"); private set
    var trueBlack by mutableStateOf(false); private set
    var palette by mutableStateOf(TerminalSchemes.default.id); private set
    var terminalFont by mutableStateOf(TerminalFonts.default.id); private set
    var font by mutableIntStateOf(14); private set
    var keepAwake by mutableStateOf(false); private set
    var hapticKeys by mutableStateOf(true); private set
    var confirmMultilinePaste by mutableStateOf(true); private set
    var bell by mutableStateOf(BellMode.Vibrate); private set
    var startup by mutableStateOf(DEFAULT_STARTUP); private set
    var keys by mutableStateOf(QuickKeyLayout.DEFAULT); private set
    var snippets by mutableStateOf(""); private set
    var launchers by mutableStateOf(emptyList<CliLauncher>()); private set
    var linuxHintDismissed by mutableStateOf(false); private set
    var preferFocus by mutableStateOf(false); private set
    var recent by mutableStateOf("/root\n/"); private set
    val snippetList get() = snippets.lines().filter { it.isNotBlank() }

    init { reload() }

    fun reload() {
        val values = store.all
        fun text(name: String) = values[name] as? String
        fun flag(name: String, fallback: Boolean = false) = values[name] as? Boolean ?: fallback
        fun number(name: String, fallback: Int, range: IntRange) =
            ((values[name] as? Int) ?: fallback).coerceIn(range)
        val legacyAccent = when {
            flag("dynamicColors") -> AccentSource.Wallpaper
            values["accentHue"] is Int -> AccentSource.Custom
            else -> AccentSource.Paper
        }
        appTheme = enumOr(text("appTheme"), AppTheme.System)
        accentSource = enumOr(text("accentSource"), legacyAccent)
        accentHue = number("accentHue", 168, 0..359)
        accentChroma = number("accentChroma", 65, 20..90)
        paletteStyle = text("paletteStyle")?.takeIf { it in WorkspacePaletteStyles } ?: "TonalSpot"
        trueBlack = flag("trueBlack")
        palette = TerminalSchemes.get(text("palette")).id
        terminalFont = TerminalFonts.get(text("terminalFont")).id
        font = number("font", 14, 8..28)
        keepAwake = flag("keepAwake")
        hapticKeys = flag("hapticKeys", true)
        confirmMultilinePaste = flag("confirmPaste", true)
        bell = enumOr(text("bell"), BellMode.Vibrate)
        // Older releases only wrote this key on explicit selection or backup restore.
        startup = text("startup")?.takeIf(::validStartup) ?: DEFAULT_STARTUP
        keys = runCatching { QuickKeyLayout.parse(text("keys") ?: QuickKeyLayout.DEFAULT).encode() }
            .getOrDefault(QuickKeyLayout.DEFAULT)
        snippets = text("snippets").orEmpty()
        launchers = decodeLaunchers(text("launchers") ?: "[]")
        recent = text("recent")?.lines()?.filter(::validDirectory)?.distinct()?.take(8)
            ?.takeIf { it.isNotEmpty() }?.joinToString("\n") ?: "/root\n/"
        linuxHintDismissed = flag("linuxHintDismissed")
        preferFocus = flag("folioFocus")
    }

    @JvmName("updateAppTheme") fun setAppTheme(value: AppTheme) {
        appTheme = value
        edit { putString("appTheme", value.name) }
    }

    @JvmName("updateAccentSource") fun setAccentSource(value: AccentSource) {
        accentSource = value
        edit { putString("accentSource", value.name).putBoolean("dynamicColors", value == AccentSource.Wallpaper) }
    }

    @JvmName("updateAccent") fun setAccent(hue: Int = accentHue, chroma: Int = accentChroma) {
        accentHue = hue.coerceIn(0, 359)
        accentChroma = chroma.coerceIn(20, 90)
        edit { putInt("accentHue", accentHue).putInt("accentChroma", accentChroma) }
    }

    @JvmName("updatePaletteStyle") fun setPaletteStyle(value: String) {
        require(value in WorkspacePaletteStyles)
        paletteStyle = value
        edit { putString("paletteStyle", value) }
    }

    @JvmName("updateTrueBlack") fun setTrueBlack(value: Boolean) {
        trueBlack = value
        edit { putBoolean("trueBlack", value) }
    }

    @JvmName("updateTerminalScheme") fun setTerminalScheme(id: String) {
        palette = TerminalSchemes.get(id).id
        edit { putString("palette", palette) }
    }

    @JvmName("updateTerminalTypeface") fun setTerminalTypeface(id: String) {
        terminalFont = TerminalFonts.get(id).id
        edit { putString("terminalFont", terminalFont) }
    }

    @JvmName("updateTerminalFont") fun setTerminalFont(value: Int) {
        font = value.coerceIn(8, 28)
        edit { putInt("font", font) }
    }

    /** One editor transaction; do not expose intermediate color combinations or reset unrelated keys. */
    fun resetAppearance() {
        edit {
            putString("appTheme", AppTheme.System.name)
            putString("accentSource", AccentSource.Terminal.name)
            putBoolean("dynamicColors", false)
            putInt("accentHue", 168)
            putInt("accentChroma", 65)
            putString("paletteStyle", "TonalSpot")
            putBoolean("trueBlack", false)
            putString("palette", TerminalSchemes.default.id)
            putString("terminalFont", TerminalFonts.default.id)
            putInt("font", 14)
        }
        reload()
    }

    @JvmName("updateKeepAwake") fun setKeepAwake(value: Boolean) { keepAwake = value; edit { putBoolean("keepAwake", value) } }
    @JvmName("updateHapticKeys") fun setHapticKeys(value: Boolean) { hapticKeys = value; edit { putBoolean("hapticKeys", value) } }
    @JvmName("updateConfirmMultilinePaste") fun setConfirmMultilinePaste(value: Boolean) { confirmMultilinePaste = value; edit { putBoolean("confirmPaste", value) } }
    @JvmName("updateBell") fun setBell(value: BellMode) { bell = value; edit { putString("bell", value.name) } }

    @JvmName("updateStartup") fun setStartup(value: String) {
        require(validStartup(value))
        startup = value
        edit { putString("startup", value) }
    }

    @JvmName("updateKeys") fun setKeys(value: QuickKeyLayout) {
        keys = QuickKeyLayout.parse(value.encode()).encode()
        edit { putString("keys", keys) }
    }

    @JvmName("updateSnippets") fun setSnippets(value: String) {
        require(value.length <= 16384) { "Saved commands exceed 16,384 characters" }
        snippets = value
        edit { putString("snippets", value) }
    }

    // Per-device layout, not a portable shell preference. A phone and a tablet need not share it.
    fun rememberFocus(value: Boolean) {
        if (preferFocus != value) {
            preferFocus = value
            edit { putBoolean("folioFocus", value) }
        }
    }

    fun dismissLinuxHint() { linuxHintDismissed = true; edit { putBoolean("linuxHintDismissed", true) } }

    fun visit(path: String) {
        if (!validDirectory(path) || path == recent.substringBefore('\n')) return
        recent = (listOf(path) + recent.lines()).distinct().take(8).joinToString("\n")
        edit { putString("recent", recent) }
    }

    suspend fun saveLaunchers(value: List<CliLauncher>) {
        val expected = launchers
        launcherWrites.withLock {
            check(expected == launchers) { "Launchers changed. Review and retry." }
            commitLaunchers(value)
        }
    }

    /** An installer can finish during a manual launcher edit. Merge against the latest committed rows. */
    internal suspend fun addLauncherIfMissing(item: CliLauncher) {
        launcherWrites.withLock {
            if (launchers.none { it.environmentId == item.environmentId && it.arguments == item.arguments }) {
                commitLaunchers(launchers + item)
            }
        }
    }

    private suspend fun commitLaunchers(value: List<CliLauncher>) {
        require(value.size <= 50 && value.map { it.id }.distinct().size == value.size)
        val rows = value.map { it.copy(arguments = it.arguments.toList()).validated() }
        withContext(NonCancellable) {
            withContext(Dispatchers.IO) {
                val json = JSONArray()
                rows.forEach { item ->
                    json.put(JSONObject().put("id", item.id).put("name", item.name)
                        .put("environmentId", item.environmentId).put("directory", item.directory)
                        .put("arguments", JSONArray(item.arguments)))
                }
                check(store.edit().putString("launchers", json.toString()).commit()) { "Could not save launchers" }
            }
            launchers = rows
        }
    }

    // A malformed shortcut must not hide all valid shortcuts or become an executable command.
    private fun decodeLaunchers(encoded: String): List<CliLauncher> {
        val rows = runCatching { JSONArray(encoded) }.getOrNull() ?: return emptyList()
        val ids = mutableSetOf<String>()
        return buildList {
            repeat(minOf(rows.length(), 50)) { index ->
                val item = runCatching {
                    val row = rows.getJSONObject(index)
                    val argv = row.getJSONArray("arguments")
                    require(argv.length() in 1..64)
                    CliLauncher(row.get("id") as String, row.get("name") as String,
                        row.get("environmentId") as String, row.get("directory") as String,
                        List(argv.length()) { argv.get(it) as String }).validated()
                }.getOrNull()
                if (item != null && ids.add(item.id)) add(item)
            }
        }
    }

    private fun validDirectory(path: String) =
        path.startsWith('/') && path.length <= 4096 && path.none(Char::isISOControl)
}

private inline fun <reified T : Enum<T>> enumOr(value: String?, fallback: T): T =
    enumValues<T>().firstOrNull { it.name == value } ?: fallback
