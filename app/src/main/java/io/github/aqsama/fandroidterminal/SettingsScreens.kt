// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.aqsama.fandroidterminal.designsystem.WorkspacePaletteStyles
import io.github.aqsama.fandroidterminal.runtime.QuickKeyLayout
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import io.github.aqsama.fandroidterminal.terminal.TerminalFont
import io.github.aqsama.fandroidterminal.terminal.TerminalFonts
import io.github.aqsama.fandroidterminal.terminal.TerminalScheme
import io.github.aqsama.fandroidterminal.terminal.TerminalSchemes
import kotlin.math.roundToInt

private data class SettingLink(val screen: Screen, val title: String, val detail: String)

@Composable
internal fun SettingsHome(preferences: Preferences, environmentCount: Int, open: (Screen) -> Unit) {
    var input by rememberSaveable { mutableStateOf("") }
    val query = remember(input) { SettingsQuery(input) }
    val focus = LocalFocusManager.current
    val scheme = TerminalSchemes.get(preferences.palette)
    val font = TerminalFonts.get(preferences.terminalFont)
    val layout = remember(preferences.keys) { QuickKeyLayout.parse(preferences.keys) }

    @Composable
    fun link(screen: Screen, summary: String, vararg controls: Int): SettingLink? {
        val title = stringResource(screen.titleRes)
        if (query.empty) return SettingLink(screen, title, summary)
        val details = controls.map { stringResource(it) } + when (screen) {
            Screen.Appearance -> TerminalSchemes.all.map { it.name } + TerminalFonts.all.map { it.name }
            Screen.Keyboard -> shortcuts.map { ltr(it.second) }
            Screen.Access -> listOf("Shizuku", "root", "chroot")
            Screen.Environments -> listOf("DNS", "Debian", "Ubuntu", "Alpine", "PRoot")
            else -> emptyList()
        }
        val matched = query.match(title, summary, details) ?: return null
        return SettingLink(screen, title, matched)
    }

    val groups = listOf(
        R.string.studio_terminal to listOfNotNull(
            link(Screen.Appearance, ltr("${scheme.name} · ${font.name} · ${preferences.font} sp"),
                R.string.terminal_color_scheme, R.string.terminal_font_title, R.string.app_theme_title,
                R.string.settings_text_size, R.string.accent_source, R.string.theme_true_black,
                R.string.theme_palette_style, R.string.theme_dark, R.string.theme_light, R.string.theme_seed),
            link(Screen.Keyboard, stringResource(R.string.quick_keys_summary, layout.always.size, layout.expanded.size),
                R.string.hardware_shortcuts, R.string.haptic_keys, R.string.keys_termux_preset, R.string.keys_expanded),
            link(Screen.TerminalBehavior, stringResource(R.string.terminal_tools_summary),
                R.string.settings_saved_commands, R.string.bell_title, R.string.confirm_multiline_paste,
                R.string.keep_screen_awake_short, R.string.startup_open, R.string.runbook_title, R.string.home_directories),
        ),
        R.string.studio_system to listOfNotNull(
            link(Screen.Device, stringResource(R.string.device_tools_summary),
                R.string.device_network, R.string.device_volume, R.string.device_torch, R.string.device_battery),
            link(Screen.Unkernel, stringResource(R.string.studio_vm_summary), R.string.unkernel_packages),
            link(Screen.Environments, stringResource(R.string.settings_environment_count, environmentCount),
                R.string.guest_dns, R.string.guest_compatibility_mode, R.string.guest_variables, R.string.env_clone),
            link(Screen.GuestDefaults, stringResource(R.string.guest_defaults_summary),
                R.string.profile_packages, R.string.profile_development, R.string.guest_folder, R.string.guest_shell),
            link(Screen.Access, stringResource(R.string.working_mode_summary),
                R.string.device_root, R.string.shizuku_connect, R.string.shared_permission, R.string.shared_enable),
            link(Screen.Backup, stringResource(R.string.backup_summary),
                R.string.backup_encrypt, R.string.backup_password, R.string.backup_mode_export, R.string.backup_mode_restore),
        ),
        R.string.settings_help to listOfNotNull(
            link(Screen.About, ltr("${BuildConfig.VERSION_NAME} · ${BuildConfig.BUILD_COMMIT.take(7)}"),
                R.string.licenses_label, R.string.settings_capabilities, R.string.settings_about_description),
        ),
    )
    SettingsColumn {
        SearchBox(stringResource(R.string.settings_find), input, { input = it.take(256) })
        if (groups.all { it.second.isEmpty() }) {
            Text(stringResource(R.string.lab_no_results), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        groups.forEach { (label, rows) ->
            if (rows.isNotEmpty()) key(label) {
                SettingsGroup(stringResource(label)) {
                    rows.forEach { row -> key(row.screen) {
                        NavigationRow(row.screen.iconRes, row.title, row.detail) {
                            focus.clearFocus()
                            open(row.screen)
                        }
                    } }
                }
            }
        }
    }
}

/** Color, font and size use the same preview, without touching any live terminal. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AppearanceSettings(preferences: Preferences) {
    val scheme = TerminalSchemes.get(preferences.palette)
    val font = TerminalFonts.get(preferences.terminalFont)
    var size by remember(preferences.font) { mutableFloatStateOf(preferences.font.toFloat()) }
    var reset by rememberSaveable { mutableStateOf(false) }
    SettingsColumn {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val density = LocalDensity.current
            val face = font.composeFamily()
            val style = LocalTextStyle.current.copy(fontFamily = face, fontSize = size.roundToInt().sp,
                letterSpacing = 0.sp)
            val measure = androidx.compose.ui.text.rememberTextMeasurer()
            val cell = measure.measure("0000000000", style = style, maxLines = 1).size.width / 10f
            val available = with(density) { (maxWidth - 28.dp).toPx() }
            val columns = (available / cell.coerceAtLeast(1f)).toInt().coerceAtLeast(1)
            Column {
                TerminalPreview(scheme, font.id, size.roundToInt(), Modifier.fillMaxWidth().heightIn(min = 132.dp))
                Text(stringResource(R.string.pick_columns, columns), Modifier.padding(top = 4.dp, start = 4.dp),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        SchemePicker(scheme, font.composeFamily(), preferences::setTerminalScheme)
        SettingsGroup(stringResource(R.string.terminal_font_title)) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                FlowRow(Modifier.fillMaxWidth().padding(12.dp).selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TerminalFonts.all.forEach { choice ->
                        FilterChip(choice.id == font.id, { preferences.setTerminalTypeface(choice.id) },
                            label = { Text(choice.name, fontFamily = choice.composeFamily()) })
                    }
                }
            }
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                    val title = stringResource(R.string.settings_text_size)
                    val value = ltr("${size.roundToInt()} sp")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(title, Modifier.weight(1f))
                        Text(value, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    Slider(size, { size = it }, valueRange = 8f..28f, steps = 19,
                        modifier = Modifier.semantics { contentDescription = title; stateDescription = value },
                        onValueChangeFinished = { preferences.setTerminalFont(size.roundToInt()) })
                    SettingsHint(stringResource(R.string.pinch_hint))
                }
            }
        }
        AppColors(preferences)
        TextButton({ reset = true }) {
            Icon(painterResource(R.drawable.ic_restore), null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.theme_reset))
        }
    }
    if (reset) AlertDialog(onDismissRequest = { reset = false },
        text = { Text(stringResource(R.string.lab_reset_note)) },
        confirmButton = { TextButton({ preferences.resetAppearance(); reset = false }) {
            Text(stringResource(R.string.theme_reset))
        } },
        dismissButton = { TextButton({ reset = false }) { Text(stringResource(R.string.cancel_label)) } })
}

@Composable
private fun SchemePicker(current: TerminalScheme, font: FontFamily, choose: (String) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val catalog = TerminalSchemes.all
    SettingsGroup(stringResource(R.string.terminal_color_scheme)) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 12.dp)) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
                    val count = (maxWidth / (112.dp * scale)).toInt().coerceIn(1, if (expanded) 4 else 3)
                    val start = (catalog.indexOf(current) - (count - 1) / 2).coerceIn(0, (catalog.size - count).coerceAtLeast(0))
                    val visible = if (expanded) catalog else catalog.drop(start).take(count)
                    Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        visible.chunked(count).forEach { row ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                row.forEach { option ->
                                    SchemeCard(option, current.id == option.id, font, Modifier.weight(1f)) { choose(option.id) }
                                }
                                repeat(count - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
                TextButton({ expanded = !expanded }, Modifier.fillMaxWidth()) {
                    Text(stringResource(if (expanded) R.string.studio_fewer_schemes else R.string.studio_all_schemes))
                    Icon(painterResource(if (expanded) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down), null)
                }
            }
        }
    }
}

@Composable
private fun SchemeCard(scheme: TerminalScheme, selected: Boolean, font: FontFamily, modifier: Modifier, select: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val border = if (selected) BorderStroke(3.dp, colors.primary) else BorderStroke(1.dp, colors.outlineVariant)
    Column(modifier.clip(MaterialTheme.shapes.medium).selectable(selected, role = Role.RadioButton, onClick = select),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Surface(shape = MaterialTheme.shapes.large, color = Color(scheme.background), border = border,
                modifier = Modifier.fillMaxWidth().clearAndSetSemantics { }) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("$ ls", Modifier.weight(1f), color = Color(scheme.foreground), fontFamily = font,
                            fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1)
                        if (selected) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(16.dp),
                            tint = Color(scheme.foreground))
                    }
                    for (offset in listOf(1, 9)) Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        repeat(6) { i -> Box(Modifier.size(10.dp).background(Color(scheme.ansi[offset + i]), CircleShape)) }
                    }
                }
            }
        }
        Text(scheme.name, style = MaterialTheme.typography.labelMedium,
            color = if (selected) colors.primary else colors.onSurfaceVariant)
    }
}

@Composable
private fun AppColors(preferences: Preferences) {
    val modes = listOf(AppTheme.System to stringResource(R.string.theme_system),
        AppTheme.Light to stringResource(R.string.theme_light), AppTheme.Dark to stringResource(R.string.theme_dark))
    val sources = listOfNotNull(AccentSource.Paper to stringResource(R.string.book_theme),
        AccentSource.Terminal to stringResource(R.string.accent_terminal),
        AccentSource.Custom to stringResource(R.string.accent_custom),
        if (Build.VERSION.SDK_INT >= 31) AccentSource.Wallpaper to stringResource(R.string.accent_wallpaper) else null)
    SettingsGroup(stringResource(R.string.app_theme_title)) {
        SegmentedRow(stringResource(R.string.theme_mode), modes, preferences.appTheme, preferences::setAppTheme)
        SegmentedRow(stringResource(R.string.accent_source), sources, preferences.accentSource, preferences::setAccentSource)
        if (preferences.accentSource == AccentSource.Custom) AccentControls(preferences)
        SwitchRow(stringResource(R.string.theme_true_black), stringResource(R.string.theme_true_black_help),
            preferences.trueBlack, change = preferences::setTrueBlack)
    }
}

private val paletteLabels = mapOf("TonalSpot" to R.string.palette_tonal, "Neutral" to R.string.palette_neutral,
    "Vibrant" to R.string.palette_vibrant, "Expressive" to R.string.palette_expressive,
    "Monochrome" to R.string.palette_mono, "Fidelity" to R.string.palette_fidelity,
    "Rainbow" to R.string.palette_rainbow, "FruitSalad" to R.string.palette_fruit, "Content" to R.string.palette_content)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccentControls(preferences: Preferences) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(168, 200, 222, 250, 275, 305, 335, 12, 32, 50, 95, 135).forEach { hue ->
                    val color = Color.hsl(hue.toFloat(), preferences.accentChroma / 100f, .5f)
                    ColorSwatch(color.toArgb(), "$hue°", preferences.accentHue == hue, true,
                        { preferences.setAccent(hue = hue) })
                }
            }
            AccentSlider(R.string.theme_hue, preferences.accentHue, 0f..359f) { preferences.setAccent(hue = it) }
            AccentSlider(R.string.theme_chroma, preferences.accentChroma, 20f..90f) { preferences.setAccent(chroma = it) }
            Text(stringResource(R.string.theme_palette_style), style = MaterialTheme.typography.labelLarge)
            FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                WorkspacePaletteStyles.forEach { style ->
                    val label = paletteLabels[style]?.let { stringResource(it) } ?: style
                    FilterChip(preferences.paletteStyle == style, { preferences.setPaletteStyle(style) },
                        label = { Text(label) })
                }
            }
        }
    }
}

@Composable
private fun AccentSlider(label: Int, value: Int, range: ClosedFloatingPointRange<Float>, commit: (Int) -> Unit) {
    var pending by remember(value) { mutableFloatStateOf(value.toFloat()) }
    val description = stringResource(label, pending.roundToInt())
    Text(description, style = MaterialTheme.typography.labelLarge)
    Slider(pending, { pending = it }, modifier = Modifier.semantics { contentDescription = description },
        valueRange = range, onValueChangeFinished = { commit(pending.roundToInt()) })
}

private val fontFamilies by lazy {
    TerminalFonts.all.associate { font -> font.id to (font.resource?.let { FontFamily(Font(it)) } ?: FontFamily.Monospace) }
}

internal fun TerminalFont.composeFamily(): FontFamily = fontFamilies[id] ?: FontFamily.Monospace

/** A static sample session. Terminal programs and cells are LTR even when application chrome is RTL. */
@Composable
internal fun TerminalPreview(
    scheme: TerminalScheme, fontId: String, size: Int, modifier: Modifier = Modifier,
    lines: AnnotatedString? = null, edgeToEdge: Boolean = false,
) {
    val shape = if (edgeToEdge) RectangleShape else MaterialTheme.shapes.large
    val text = lines ?: remember(scheme) { sampleSession(scheme) }
    val outline = if (scheme.dark || edgeToEdge) Modifier else Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(modifier.clip(shape).background(Color(scheme.background)).then(outline)
            .then(if (edgeToEdge) Modifier else Modifier.horizontalScroll(rememberScrollState()))
            .padding(if (edgeToEdge) 5.dp else 14.dp)) {
            Text(text, color = Color(scheme.foreground), fontFamily = TerminalFonts.get(fontId).composeFamily(),
                fontSize = size.sp, lineHeight = (size * 1.3f).sp, softWrap = edgeToEdge,
                style = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr, letterSpacing = 0.sp))
        }
    }
}

internal fun sampleSession(scheme: TerminalScheme): AnnotatedString = buildAnnotatedString {
    fun color(index: Int, value: String, bold: Boolean = false) =
        withStyle(SpanStyle(color = Color(scheme.ansi[index]), fontWeight = if (bold) FontWeight.Bold else null)) { append(value) }
    fun prompt(command: String) {
        color(2, "root@debian", true)
        append(":")
        color(4, "~/app", true)
        append("$ $command")
    }
    prompt("ls\n")
    color(4, "src", true); append("  "); color(4, "assets", true); append("  ")
    color(2, "README.md", true); append("  "); color(5, "main.kt"); append("\n")
    prompt("git diff --stat\n")
    append(" main.kt | 4 "); color(2, "++"); color(1, "--"); append("\n")
    prompt("")
    withStyle(SpanStyle(background = Color(scheme.foreground))) { append(" ") }
}

private val shortcuts = listOf(
    R.string.jump_shortcut to "Ctrl+Shift+K", R.string.commands_title to "Ctrl+Shift+P",
    R.string.new_session to "Ctrl+Shift+N", R.string.close_session to "Ctrl+Shift+W",
    R.string.switch_session to "Ctrl+(Shift)+Tab", R.string.copy_label to "Ctrl+Shift+C",
    R.string.paste_label to "Ctrl+Shift+V", R.string.terminal_text_size to "Ctrl+Shift+= / −",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun KeyboardSettings(preferences: Preferences) {
    val layout = remember(preferences.keys) { QuickKeyLayout.parse(preferences.keys) }
    SettingsColumn(horizontalPadding = 0.dp) {
        QuickControlsEditor(layout.tokens, TerminalSchemes.get(preferences.palette), preferences.terminalFont) { tokens ->
            preferences.setKeys(QuickKeyLayout.parse(tokens.joinToString(" ")))
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            SettingsGroup {
                SwitchRow(stringResource(R.string.haptic_keys), checked = preferences.hapticKeys, icon = R.drawable.ic_keyboard,
                    change = preferences::setHapticKeys)
            }
            SettingsGroup(stringResource(R.string.hardware_shortcuts)) {
                SettingsHint(stringResource(R.string.settings_shortcut_focus), Modifier.padding(12.dp))
                shortcuts.forEach { (label, keys) ->
                    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        FlowRow(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(14.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(stringResource(label), style = MaterialTheme.typography.bodyMedium)
                            Text(ltr(keys), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun TerminalBehaviorSettings(
    preferences: Preferences, environments: List<LinuxEnvironment>,
    androidHome: String = LocalContext.current.filesDir.absolutePath,
) {
    val choices = listOf(DEFAULT_STARTUP to stringResource(R.string.runbook_title),
        "Android" to stringResource(R.string.android_shell),
        "Sessions" to stringResource(R.string.sessions_label),
        "Environments" to stringResource(R.string.environments_label)) + environments.filter { it.ready }.map { it.id to it.name }
    val bells = listOf(BellMode.Off to stringResource(R.string.bell_off),
        BellMode.Vibrate to stringResource(R.string.bell_vibrate), BellMode.Flash to stringResource(R.string.bell_flash))
    SettingsColumn {
        SettingsGroup(stringResource(R.string.startup_title)) {
            ChoiceRow(stringResource(R.string.startup_open), R.drawable.ic_shell, choices, preferences.startup, preferences::setStartup)
            SwitchRow(stringResource(R.string.keep_screen_awake_short), stringResource(R.string.while_terminal_visible),
                preferences.keepAwake, R.drawable.ic_workspace, change = preferences::setKeepAwake)
        }
        SettingsGroup(stringResource(R.string.input_title)) {
            SegmentedRow(stringResource(R.string.bell_title), bells, preferences.bell, preferences::setBell)
            SwitchRow(stringResource(R.string.confirm_multiline_paste), stringResource(R.string.confirm_multiline_paste_help),
                preferences.confirmMultilinePaste, R.drawable.ic_paste, change = preferences::setConfirmMultilinePaste)
        }
        SavedCommandsEditor(preferences)
        HomeDirectories(androidHome)
    }
}

@Composable
private fun HomeDirectories(androidHome: String) {
    val context = LocalContext.current
    var copyResult by remember(androidHome) { mutableStateOf<Int?>(null) }
    SettingsGroup(stringResource(R.string.home_directories)) {
        SettingsRow(stringResource(R.string.android_shell), summary = ltr(androidHome), icon = R.drawable.ic_android) {
            IconButton(onClick = {
                copyResult = try {
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("HOME", androidHome))
                    R.string.lab_home_copied
                } catch (_: RuntimeException) {
                    R.string.device_copy_failed
                }
            }) { Icon(painterResource(R.drawable.ic_copy), stringResource(R.string.lab_home_copy)) }
        }
        copyResult?.let {
            SettingsHint(stringResource(it), Modifier.padding(12.dp).semantics { liveRegion = LiveRegionMode.Polite })
        }
        SettingsRow(stringResource(R.string.linux_home_title), summary = stringResource(R.string.guest_home_help), icon = R.drawable.ic_debian)
    }
}

private data class CommandEdit(val index: Int, val original: String)

@Composable
private fun SavedCommandsEditor(preferences: Preferences) {
    val commands = remember(preferences.snippets) { preferences.snippetList }
    var editing by retain { mutableStateOf<CommandEdit?>(null) }
    var removing by remember { mutableStateOf<CommandEdit?>(null) }
    var query by remember { mutableStateOf("") }
    var limit by remember(query, commands) { mutableIntStateOf(12) }
    val matches = remember(query, commands) {
        commands.indices.filter { commands[it].contains(query.trim(), ignoreCase = true) }
    }
    SettingsGroup(stringResource(R.string.settings_saved_commands)) {
        SettingsHint(stringResource(R.string.studio_saved_hint), Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
        if (commands.size > 12 || query.isNotEmpty()) {
            SearchBox(stringResource(R.string.find_saved_command), query, { query = it.take(256) }, Modifier.padding(8.dp))
            if (matches.isEmpty()) SettingsHint(stringResource(R.string.no_matching_actions), Modifier.padding(12.dp))
        }
        SettingsRow(stringResource(R.string.add_saved_command), icon = R.drawable.ic_add,
            modifier = Modifier.clickable(role = Role.Button) { editing = CommandEdit(-1, "") })
        matches.take(limit).forEach { index ->
            val command = commands[index]
            val request = CommandEdit(index, command)
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(command, Modifier.weight(1f).clickable(role = Role.Button,
                        onClickLabel = stringResource(R.string.edit_label)) { editing = request }
                        .heightIn(min = 48.dp).padding(10.dp), maxLines = 3, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
                    IconButton({ removing = request }) {
                        Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.delete_menu))
                    }
                }
            }
        }
        if (limit < matches.size) TextButton({ limit += 12 }, Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.lab_more_commands, matches.size - limit))
        }
    }
    removing?.let { request ->
        AlertDialog(onDismissRequest = { removing = null }, title = { Text(stringResource(R.string.remove_saved_command)) },
            text = { Text(request.original, style = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr),
                modifier = Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton(onClick = {
                    val latest = preferences.snippetList
                    if (latest.getOrNull(request.index) == request.original) {
                        preferences.setSnippets(latest.filterIndexed { i, _ -> i != request.index }.joinToString("\n"))
                    }
                    removing = null
                }) { Text(stringResource(R.string.delete_menu), color = MaterialTheme.colorScheme.error) }
            }, dismissButton = { TextButton({ removing = null }) { Text(stringResource(R.string.cancel_label)) } })
    }
    editing?.let { request ->
        CommandEditor(request, preferences, dismiss = { editing = null }) {
            query = ""
            editing = null
        }
    }
}

@Composable
private fun CommandEditor(request: CommandEdit, preferences: Preferences, dismiss: () -> Unit, saved: () -> Unit) {
    // Never keep a potentially sensitive command in a saved-state Bundle or silently retarget a restored index.
    var text by retain(request) { mutableStateOf(request.original) }
    var failure by remember { mutableStateOf<Int?>(null) }
    val error = failure ?: savedCommandError(text)
    val identity = stringResource(if (request.index < 0) R.string.add_saved_command else R.string.edit_label)
    CommandSurface(stringResource(R.string.settings_saved_commands), identity, dismiss) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(text, {
                if (it.length > 16_384) failure = R.string.saved_commands_size_limit
                else { text = it; failure = null }
            }, modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.command_label)) }, isError = error != null, minLines = 2, maxLines = 8,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
            if (error != null) Text(stringResource(error), color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            SettingsHint(stringResource(R.string.settings_command_privacy))
            Button(enabled = text.isNotBlank() && error == null, modifier = Modifier.fillMaxWidth(), onClick = {
                val latest = preferences.snippetList.toMutableList()
                when {
                    request.index < 0 -> latest.add(text)
                    latest.getOrNull(request.index) == request.original -> latest[request.index] = text
                    else -> { failure = R.string.lab_changed_command; return@Button }
                }
                val value = latest.joinToString("\n")
                if (value.length > 16_384) failure = R.string.saved_commands_size_limit
                else {
                    preferences.setSnippets(value)
                    saved()
                }
            }) { Text(stringResource(R.string.save_label)) }
            TextButton(dismiss, Modifier.fillMaxWidth()) { Text(stringResource(R.string.cancel_label)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AboutSettings(licenses: () -> Unit) {
    val build = "${BuildConfig.VERSION_CODE} · ${BuildConfig.BUILD_COMMIT.take(12)}"
    SettingsColumn {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.primaryContainer) {
            FlowRow(Modifier.fillMaxWidth().padding(20.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(painterResource(R.drawable.ic_launcher), null, Modifier.size(48.dp), tint = Color.Unspecified)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("FAndroidTerminal", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                    Text(ltr(BuildConfig.VERSION_NAME), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.lab_build, ltr(build)), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        SettingsGroup {
            SettingsRow(stringResource(R.string.settings_capabilities), summary = stringResource(R.string.settings_capabilities_help))
            NavigationRow(R.drawable.ic_info, stringResource(R.string.licenses_label), ltr("GPL-3.0-only"), licenses)
        }
    }
}
