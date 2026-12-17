// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import io.github.aqsama.fandroidterminal.sessions.TerminalService
import org.robolectric.Robolectric
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import io.github.aqsama.fandroidterminal.designsystem.TerminalTheme
import io.github.aqsama.fandroidterminal.runtime.QuickKeyLayout
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import io.github.aqsama.fandroidterminal.runtime.linux.ReadOnlyGuestFiles
import io.github.aqsama.fandroidterminal.runtime.linux.GuestFiles
import io.github.aqsama.fandroidterminal.sessions.SessionStatus
import io.github.aqsama.fandroidterminal.terminal.TerminalSchemes
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the real app chrome on the JVM for design review (no emulator, no device):
 *   ./gradlew :app:testDebugUnitTest --tests '*Screenshots*' -Proborazzi.record
 * PNGs land in build/screenshots. The native terminal cannot run on the JVM, so its viewport
 * shows [TerminalPreview] in the same scheme and font.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class Screenshots {
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val debian = LinuxEnvironment("d1", "Debian Work", state = "Ready", distribution = "debian", release = "13.7")
    private val ubuntu = LinuxEnvironment("u1", "Ubuntu Lab", state = "Ready", distribution = "ubuntu", release = "24.04")
    private val alpine = LinuxEnvironment("a1", "Alpine Mini", state = "Ready", distribution = "alpine", release = "3.22")
    private val sessions = listOf(
        SessionListEntry("s1", "Shell 1", null, false, SessionStatus.Running),
        SessionListEntry("s2", "Terminal 1", "d1", false, SessionStatus.Running),
        SessionListEntry("s3", "opencode", "d1", false, SessionStatus.Running),
        SessionListEntry("s4", "Terminal 1", "u1", false, SessionStatus.Exited(0)),
        SessionListEntry("s5", "build log", "d1", true, SessionStatus.Running),
    )

    private fun preferences(scheme: String = "Graphite") = Preferences(context).apply {
        setTerminalScheme(scheme); setTerminalTypeface("JetBrainsMono"); setTerminalFont(14); setAccentSource(AccentSource.Paper)
    }

    private fun shot(name: String, dark: Boolean = true, rtl: Boolean = false, scheme: String = "Graphite", content: @Composable (Preferences) -> Unit) {
        val prefs = preferences(scheme)
        captureRoboImage("${System.getProperty("roborazzi.output.dir") ?: "build/screenshots"}/${name}.png") {
            val seed = Color(TerminalSchemes.get(prefs.palette).ansi[4])
            TerminalTheme(dark, seed = seed, paper = prefs.accentSource == AccentSource.Paper) {
                CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content(prefs) }
                }
            }
        }
    }

    private val noActions = WorkspaceActions({}, { _, _ -> }, {}, { _, _ -> }, {}, {})

    @Composable
    private fun Workspace(prefs: Preferences, expanded: Boolean = false, selected: String = "s2", typing: Boolean = false, firstRun: Boolean = false, mode: StudioMode = StudioMode.Default, supported: Boolean = true) {
        val names = mapOf(null to "Android", "d1" to "Debian Work", "u1" to "Ubuntu Lab")
        val dist = mapOf(null to null, "d1" to "debian", "u1" to "ubuntu")
        val tabs = sessions.filterNot { it.archived || (firstRun && it.id != selected) }.map { WorkspaceTab(it, names[it.environmentId]!!, dist[it.environmentId], if (it.environmentId == null) "Android · App UID" else "${names[it.environmentId]} · PRoot") }
        val scheme = TerminalSchemes.get(prefs.palette)
        val current = tabs.first { it.entry.id == selected }
        val model = StudioModel(current, tabs, if (firstRun) listOf("s1") else listOf(selected, "s3", "s1"),
            null, true, typing, if (current.entry.environmentId == null) null else "/root/app", null, firstRun,
            Color(scheme.background), Color(scheme.foreground), supportsIntegrated = supported, sessionCount = if (firstRun) 1 else sessions.size)
        val acts = StudioActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
        val files: @Composable (() -> Unit) -> Unit = {
            val directory = ReadOnlyGuestFiles.Directory(listOf(
                ReadOnlyGuestFiles.Entry("src", true, 0),
                ReadOnlyGuestFiles.Entry("assets", true, 0),
                ReadOnlyGuestFiles.Entry("README.md", false, 374),
                ReadOnlyGuestFiles.Entry("main.kt", false, 1953),
            ))
            ReadOnlyFilesContent(debian.name, 3, "/root/app", directory, false, false, { _, _ -> }, {}, {}, {}, onNewShell = {}, onSendPath = {})
        }
        FolioWorkspace(model, acts, initial = if (typing || expanded) StudioMode.Focus else mode,
            directory = { tools, close -> Directory(selected, compact = true, close = close, tools = tools) },
            files = files) { showKeys, _ ->
            Column(Modifier.fillMaxSize()) {
                val entry = current.entry
                val shellSample = if (entry.environmentId == null) androidx.compose.ui.text.AnnotatedString(
                    "$ pwd\n/data/user/0/io.github.aqsama.fandroidterminal/files\n$ ls\nprojects   notes.txt\n$ "
                ) else sampleSession(scheme)
                TerminalPreview(scheme, prefs.terminalFont, prefs.font, Modifier.weight(1f).fillMaxWidth(), shellSample, edgeToEdge = true)
                if (showKeys) TerminalKeyControls(QuickKeyLayout.parse(prefs.keys), true, remember { TerminalModifiers() }, null,
                    DockActions({}, {}, {}, {}, {}, toggleKeyboard = {}, imeVisible = typing), initiallyExpanded = expanded)
            }
        }
    }

    @Composable
    private fun Directory(selected: String, compact: Boolean = false, close: (() -> Unit)? = null, tools: Boolean = false) {
        WorkspaceSidebarContent(Screen.Terminal, emptySet(), sessions, listOf(debian, ubuntu),
            selected, {}, {}, { _, _ -> }, {}, recent = listOf("s2", "s3", "s1"),
            chooseEnvironment = {}, compact = compact, close = close, toolsInitiallyOpen = tools)
    }

    @Test fun workspace() = shot("01-workspace-dark") { Workspace(it) }
    @Test fun workspaceExpanded() = shot("02-workspace-expanded-dracula", scheme = "Dracula") { Workspace(it, expanded = true) }
    @Test fun workspaceLight() = shot("03-workspace-light", dark = false, scheme = "GitHubLight") { Workspace(it, selected = "s1") }
    @Config(sdk = [35], qualifiers = "ar-ldrtl-w411dp-h891dp-xxhdpi")
    @Test fun workspaceRtl() = shot("04-workspace-rtl", rtl = true, scheme = "TokyoNight") { Workspace(it) }
    @Test fun drawer() = shot("05-drawer") {
        val alpineBusy = alpine.copy(state = "Downloading Linux image: 62%")
        val drawerSessions = listOf(
            SessionListEntry("s1", "Shell 1", null, false, SessionStatus.Running, io.github.aqsama.fandroidterminal.runtime.ExecutionMode.Android),
            SessionListEntry("s6", "adb-bridge", null, false, SessionStatus.Running, io.github.aqsama.fandroidterminal.runtime.ExecutionMode.Shizuku),
            SessionListEntry("s2", "Terminal 1", "d1", false, SessionStatus.Running, io.github.aqsama.fandroidterminal.runtime.ExecutionMode.PRoot),
            SessionListEntry("s3", "opencode", "d1", false, SessionStatus.Running, io.github.aqsama.fandroidterminal.runtime.ExecutionMode.PRoot),
            SessionListEntry("s4", "Terminal 1", "u1", false, SessionStatus.Exited(0), io.github.aqsama.fandroidterminal.runtime.ExecutionMode.PRoot),
            SessionListEntry("s7", "kernel-dbg", "u1", false, SessionStatus.Running, io.github.aqsama.fandroidterminal.runtime.ExecutionMode.Chroot),
            SessionListEntry("s5", "build log", "d1", true, SessionStatus.Running, io.github.aqsama.fandroidterminal.runtime.ExecutionMode.PRoot),
        )
        val drawerLaunchers = listOf(
            io.github.aqsama.fandroidterminal.runtime.linux.CliLauncher("l1", "OpenCode", "d1", "/root", listOf("/usr/local/bin/opencode")),
            io.github.aqsama.fandroidterminal.runtime.linux.CliLauncher("l2", "htop", "d1", "/root", listOf("/usr/bin/htop")),
        )
        Surface(Modifier.fillMaxHeight().width(340.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
            WorkspaceSidebarContent(
                screen = Screen.Terminal,
                busy = setOf("a1"),
                sessions = drawerSessions,
                environments = listOf(debian, ubuntu, alpineBusy),
                selectedId = "s2",
                navigate = {},
                select = {},
                action = { _, _ -> },
                newSession = {},
                launchers = drawerLaunchers,
                archivedInitiallyExpanded = true,
            )
        }
    }
    @Config(sdk = [35], qualifiers = "ar-ldrtl-w411dp-h891dp-xxhdpi")
    @Test fun drawerRtl() = shot("05b-drawer-rtl", rtl = true) {
        val alpineBusy = alpine.copy(state = "جارٍ تنزيل صورة Linux: 62%")
        val drawerSessions = listOf(
            SessionListEntry("s1", "Shell 1", null, false, SessionStatus.Running, io.github.aqsama.fandroidterminal.runtime.ExecutionMode.Root),
            SessionListEntry("s2", "Terminal 1", "d1", false, SessionStatus.Running, io.github.aqsama.fandroidterminal.runtime.ExecutionMode.PRoot),
            SessionListEntry("s3", "opencode", "d1", false, SessionStatus.Running, io.github.aqsama.fandroidterminal.runtime.ExecutionMode.PRoot),
            SessionListEntry("s4", "Terminal 1", "u1", false, SessionStatus.Exited(0), io.github.aqsama.fandroidterminal.runtime.ExecutionMode.PRoot),
            SessionListEntry("s5", "build log", "d1", true, SessionStatus.Running, io.github.aqsama.fandroidterminal.runtime.ExecutionMode.PRoot),
        )
        val drawerLaunchers = listOf(
            io.github.aqsama.fandroidterminal.runtime.linux.CliLauncher("l1", "OpenCode", "d1", "/root", listOf("/usr/local/bin/opencode")),
        )
        Surface(Modifier.fillMaxHeight().width(340.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
            WorkspaceSidebarContent(
                screen = Screen.Terminal,
                busy = setOf("a1"),
                sessions = drawerSessions,
                environments = listOf(debian, ubuntu, alpineBusy),
                selectedId = "s2",
                navigate = {},
                select = {},
                action = { _, _ -> },
                newSession = {},
                launchers = drawerLaunchers,
            )
        }
    }
    @Test fun settingsHome() = shot("06-settings-home") { prefs -> Column { ScreenBar("Settings", R.drawable.ic_settings, {}, stringResource(R.string.terminal_label)); SettingsHome(prefs, 3) {} } }
    @Test fun appearance() = shot("07-appearance", scheme = "Catppuccin") { prefs -> Column { ScreenBar("Appearance", R.drawable.ic_palette, {}, stringResource(R.string.settings_label)); AppearanceSettings(prefs) } }
    @Test fun appearanceLight() = shot("08-appearance-light", dark = false, scheme = "Paper") { prefs -> Column { ScreenBar("Appearance", R.drawable.ic_palette, {}, stringResource(R.string.settings_label)); AppearanceSettings(prefs) } }
    @Test fun keyboard() = shot("09-keyboard") { prefs -> Column { ScreenBar("Quick keys", R.drawable.ic_keyboard, {}, stringResource(R.string.settings_label)); KeyboardSettings(prefs) } }
    @Test fun terminalBehavior() = shot("10-terminal-settings") { prefs -> Column { ScreenBar(stringResource(R.string.terminal_tools), R.drawable.ic_terminal, {}, stringResource(R.string.settings_label)); TerminalBehaviorSettings(prefs, listOf(debian), "/data/user/0/io.github.aqsama.fandroidterminal/files") } }
    @Test fun environments() = shot("11-environments") {
        Column {
            ScreenBar("Environments", R.drawable.ic_environments, {})
            EnvironmentList(listOf(debian, ubuntu, alpine), mapOf(null to 1, "d1" to 3, "u1" to 1), 1, mapOf("a1" to "Downloading Alpine: 45%"), true,
                dismissError = {}, install = {}, restore = {}, restoreDetails = {}, open = {}, files = {}, settings = {}, manageSessions = {}, action = { _, _ -> }, cancel = {}, archivedCounts = mapOf("d1" to 1), backups = {}, project = {})
        }
    }
    @Config(sdk = [35], qualifiers = "ar-ldrtl-w411dp-h891dp-xxhdpi")
    @Test fun settingsRtl() = shot("12-settings-rtl", rtl = true) { prefs -> Column { ScreenBar(androidx.compose.ui.res.stringResource(R.string.settings_label), R.drawable.ic_settings, {}, stringResource(R.string.terminal_label)); SettingsHome(prefs, 3) {} } }

    private fun destination(name: String, screen: Screen, dark: Boolean = true, rtl: Boolean = false, scale: Float = 1f,
        parent: Int = R.string.terminal_label,
        content: @Composable (Preferences) -> Unit) = shot(name, dark, rtl) { prefs ->
        val current = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(current.density, scale)) {
            Column(Modifier.fillMaxSize()) {
                ScreenBar(if (screen is Screen.Files) stringResource(R.string.files_in, debian.name)
                    else stringResource(screen.titleRes), screen.iconRes, {}, stringResource(parent))
                Box(Modifier.weight(1f)) { content(prefs) }
            }
        }
    }

    @Test fun switcher() = shot("13-sessions") {
        Directory("s2")
    }

    @Test fun vm() = destination("14-linux-vm", Screen.Unkernel) {
        UnkernelLaunch(remember { UnkernelOwner().apply { state = UnkernelImage.State.Missing } }, {})
    }

    @Config(sdk = [35], qualifiers = "ar-ldrtl-w360dp-h740dp-xhdpi")
    @Test fun vmArabic() = destination("15-linux-vm-ar", Screen.Unkernel, dark = false, rtl = true) {
        UnkernelLaunch(remember { UnkernelOwner().apply { state = UnkernelImage.State.Ready } }, {})
    }

    @Test fun tools() = destination("16-device", Screen.Device) { DeviceToolsScreen(onBack = {}) }
    @Test fun launchers() = destination("17-launchers", Screen.Launchers) {
        LauncherScreen(it, listOf(debian), {}, { false }, packages = {})
    }
    @Test fun about() = destination("18-about", Screen.About) { AboutSettings {} }
    @Test fun mode() = destination("19-access", Screen.Access) { SettingsColumn { WorkingModeSettings(listOf(debian)) } }

    @Config(sdk = [35], qualifiers = "w320dp-h640dp-xhdpi")
    @Test fun compactSettings() = destination("20-compact-settings", Screen.Settings, dark = false, scale = 1.35f) {
        SettingsHome(it, 0) {}
    }
    @Config(sdk = [35], qualifiers = "w320dp-h640dp-xhdpi")
    @Test fun compactWorkspace() = shot("21-compact-workspace") { Workspace(it) }
    @Config(sdk = [35], qualifiers = "w740dp-h360dp-land-xhdpi")
    @Test fun landscapeWorkspace() = shot("22-landscape") { Workspace(it) }
    @Test fun guest() = shot("23-guest") {
        Column {
            ScreenBar(debian.name, Screen.Environments.iconRes, {})
            GuestSettingsContent(debian, 3, emptyMap(), {}, archivedCount = 1) { _, _ -> }
        }
    }
    @Test fun newLinux() = destination("24-new-linux", Screen.Environments, dark = false) {
        EnvironmentList(emptyList(), emptyMap(), 0, emptyMap(), true, dismissError = {}, install = {}, restore = {},
            restoreDetails = {}, open = {}, files = {}, settings = {}, manageSessions = {}, action = { _, _ -> }, cancel = {}, backups = {})
    }

    /** The service is created, never started: no native session or network operation is launched. */
    private fun serviceScreen(name: String, screen: Screen, content: @Composable (TerminalService, Preferences) -> Unit) {
        val controller = Robolectric.buildService(TerminalService::class.java).create()
        try {
            destination(name, screen) { content(controller.get(), it) }
        } finally {
            controller.destroy()
        }
    }

    @Test fun backups() = serviceScreen("25-backup", Screen.Backup) { service, prefs ->
        BackupScreen(service, prefs, remember { WorkspaceState() })
    }
    @Test fun emptyPackages() = serviceScreen("26-packages-empty", Screen.Packages()) { service, _ ->
        PackageScreen(service, environmentsPage = {}, manageSessions = {}, supported = false)
    }
    @Test fun guestDefaults() = serviceScreen("27-defaults", Screen.GuestDefaults) { service, _ ->
        GuestDefaultsScreen(service.environments.defaults)
    }
    @Test fun packagesArm() = serviceScreen("28-packages-arm", Screen.Packages()) { service, _ ->
        PackageScreen(service, environmentsPage = {}, manageSessions = {}, supported = true)
    }

    @Config(sdk = [35], qualifiers = "w320dp-h640dp-xhdpi")
    @Test fun compactDrawer() = shot("29-compact-drawer") {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLow) {
            WorkspaceSidebarContent(Screen.Terminal, emptySet(), sessions, listOf(debian, ubuntu),
                "s2", {}, {}, { _, _ -> }, {})
        }
    }

    @Test fun repairVm() = destination("30-vm-recovery", Screen.Unkernel) {
        UnkernelLaunch(remember { UnkernelOwner().apply {
            state = UnkernelImage.State.Repair
            error = R.string.unkernel_integrity_failed
        } }, {})
    }

    @Test fun library() = destination("31-package-cards", Screen.Packages()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            StudioHeading(debian.name)
            val rows = listOf(
                io.github.aqsama.fandroidterminal.runtime.linux.GuestPackage("git", "2.47.1", "2.47.2", "arm64", "main", true, "Fast, scalable, distributed revision control system", 44370176L, 9184900L, 44408576L),
                io.github.aqsama.fandroidterminal.runtime.linux.GuestPackage("git-lfs", null, "3.6", "arm64", "main", description = "Git Large File Storage"),
                io.github.aqsama.fandroidterminal.runtime.linux.GuestPackage("git-man", "2.47.2", "2.47.2", "all", "main", description = "Manual pages for Git"))
            rows.forEachIndexed { index, row ->
                PackageCard(row, index == 0, false, index == 0, true, {}, {})
            }
        }
    }

    @Config(sdk = [35], qualifiers = "w320dp-h364dp-xhdpi")
    @Test fun compactTypingSpace() = shot("32-condensed-typing") {
        Workspace(it, typing = true)
    }

    @Test fun ownerOptions() = shot("33-review-sessions") {
        OwnerSheetContent(debian.name, sessions.filter { it.environmentId == "d1" }, "s2",
            ToolReturn.from(Screen.Files("d1"), "d1"), {}, {}, { _, _ -> }, {}, {}, backToFiles = {}, editInTerminal = {})
    }

    @Test fun returnAfterSession() = shot("34-return-ready") { prefs ->
        Column(Modifier.fillMaxSize()) {
            ToolReturnBanner(alpine.name, ToolReturn.from(Screen.Files("a1"), "a1")!!, 0, false, {}, {})
            Box(Modifier.weight(1f)) { Workspace(prefs) }
        }
    }

    @Test fun liveDirectory() = destination("35-live-folders", Screen.Files("d1"), parent = R.string.runbook_title) {
        val directory = ReadOnlyGuestFiles.Directory(listOf(
            ReadOnlyGuestFiles.Entry("src", true, 0),
            ReadOnlyGuestFiles.Entry("assets", true, 0),
            ReadOnlyGuestFiles.Entry("README.md", false, 374),
            ReadOnlyGuestFiles.Entry("main.kt", false, 1953),
        ))
        ReadOnlyFilesContent(debian.name, 3, "/root/app", directory, false, false, { _, _ -> }, {}, {}, {}, onNewShell = {}, openProject = {})
    }

    @Test fun livePreview() = destination("36-live-preview", Screen.Files("d1"), dark = false) {
        val text = ReadOnlyGuestFiles.Text("# App notes\n\n- Test the new parser.\n- Keep the original data.\n")
        ReadOnlyFilesContent(debian.name, 3, "/root/app/README.md", text, true, false, { _, _ -> }, {}, {}, {}, onEditInTerminal = {}, onEditDraft = {})
    }

    @Test fun chooseSession() = shot("37-new-session") {
        SessionChooserContent(listOf(debian, ubuntu, alpine), noActions) {}
    }

    @Test fun freshInstall() = shot("38-first-shell") {
        Workspace(it, selected = "s1", firstRun = true)
    }

    @Config(sdk = [35], qualifiers = "ar-ldrtl-w360dp-h432dp-xhdpi")
    @Test fun rtlTyping() = shot("39-arabic-typing", rtl = true) { Workspace(it, typing = true) }

    @Test fun scopedTools() = shot("40-drawer-tools") {
        WorkspaceSidebarContent(Screen.Terminal, emptySet(), sessions, listOf(debian, ubuntu),
            "s2", {}, {}, { _, _ -> }, {}, toolsInitiallyOpen = true)
    }

    @Config(sdk = [35], qualifiers = "w320dp-h684dp-xxhdpi")
    @Test fun chooseAtNarrowWidth() = shot("41-narrow-linux-choice") {
        Column {
            ScreenBar(stringResource(R.string.environments_label), R.drawable.ic_environments, {})
            EnvironmentList(emptyList(), emptyMap(), 0, emptyMap(),
                supported = false, list = androidx.compose.foundation.lazy.rememberLazyListState(),
                dismissError = {}, install = {}, restore = {}, restoreDetails = {}, open = {}, files = {},
                settings = {}, manageSessions = {}, action = { _, _ -> }, cancel = {}, backups = {})
        }
    }

    @Test fun editorConfirmationBody() = shot("42-terminal-editor-details") {
        Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    androidx.compose.material3.Text(stringResource(R.string.live_context_edit_terminal),
                        style = MaterialTheme.typography.headlineSmall)
                    TerminalEditorReviewContent(debian.name, "/root/app/README.md", LiveGuestEditor.Vim)
                }
            }
        }
    }

    @Config(sdk = [35], qualifiers = "w320dp-h680dp-xxhdpi")
    @Test fun largeTextSwitch() = shot("43-sessions-large-text", dark = false) {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
            Directory("s2")
        }
    }

    @Test fun index() = shot("44-session-index") { Workspace(it, mode = StudioMode.Sessions) }
    @Test fun split() = shot("45-files-in-place") { Workspace(it, mode = StudioMode.Files) }
    @Config(sdk = [35], qualifiers = "w930dp-h568dp-xhdpi")
    @Test fun landscapeFiles() = shot("46-files-wide") { Workspace(it, mode = StudioMode.Files) }
    @Config(sdk = [35], qualifiers = "w930dp-h568dp-xhdpi")
    @Test fun landscapeIndex() = shot("47-index-wide", dark = false, scheme = "Paper") { Workspace(it) }
    @Config(sdk = [35], qualifiers = "ar-ldrtl-w320dp-h640dp-xhdpi")
    @Test fun compactFiles() = shot("48-compact-rtl-files", rtl = true) { Workspace(it, mode = StudioMode.Files) }

    @Test fun closedGuestFiles() = destination("49-closed-files", Screen.Files("d1"), parent = R.string.runbook_title) {
        GuestFilesBrowser("/root/app", listOf(GuestFiles.Entry("src", true, false, 4096L, 1792281600000L),
            GuestFiles.Entry("README.md", false, false, 374L, 1792281600000L)), openProject = {})
    }
    @Test fun editClosedGuest() = destination("50-closed-editor", Screen.Files("d1"), dark = false, parent = R.string.runbook_title) {
        GuestFilesEditor(remember { EditorDraft().apply {
            path = "/root/app/main.kt"
            baseline = "fun main() = println(\"Hello\")"
            text = "fun main() {\n    val name = \"Folio\"\n    println(name)\n}"
        } })
    }

    @Config(sdk = [35], qualifiers = "ar-ldrtl-w360dp-h700dp-xhdpi")
    @Test fun pendingRestore() = destination("51-restore-rtl", Screen.Environments, rtl = true) {
        EnvironmentList(emptyList(), emptyMap(), 0, emptyMap(), true, dismissError = {}, install = {},
            restore = {}, restoreDetails = {}, open = {}, files = {}, settings = {}, manageSessions = {},
            action = { _, _ -> }, cancel = {}, pendingRestore = true, backups = {})
    }

    @Test fun explicitReview() = shot("52-exclusive-editor-review") {
        OwnerSheetContent(debian.name, sessions.filter { it.environmentId == "d1" }, "s2",
            ToolReturn.from(Screen.Files("d1"), "d1"), {}, {}, { _, _ -> }, {}, {}, backToFiles = {},
            reviewingAppEditor = true, draftName = "main.kt")
    }

    @Test fun chooseLiveFile() = shot("53-live-choose-file", dark = false) {
        OwnerSheetContent(debian.name, sessions.filter { it.environmentId == "d1" }, "s2",
            ToolReturn.from(Screen.Files("d1"), "d1"), {}, {}, { _, _ -> }, {}, {}, backToFiles = {})
    }

    @Config(sdk = [35], qualifiers = "w320dp-h640dp-xhdpi")
    @Test fun firstVm() = shot("54-first-shell-vm") { Workspace(it, selected = "s1", firstRun = true, supported = false) }

    @Test fun packagesWithSessions() = shot("55-packages-with-sessions") {
        Column(Modifier.padding(18.dp)) {
            PackageCatalogHeader(debian, 3, 1, 1797451200000L, null, 73, false, false) {}
        }
    }
    @Test fun reconnectFailure() = shot("56-reconnect-failure") { ConnectionPane {} }

    @Test fun liveGuestDraft() = destination("57-live-draft", Screen.Files("d1"), parent = R.string.runbook_title) {
        GuestFilesEditor(remember { EditorDraft().apply {
            startEditor("/root/app/main.kt", "/root/app/main.kt", "val title = 1\nval test = 0\nval port = 9090\n")
            text = "val title = 1\nval test = 0\nval port = 9443\n"
            files.offset = text.indexOf("val port")
        } }, owners = 3, browse = {}, reload = {}, androidCopy = {}, pinForLater = {},
            continueInTerminal = {}, checkAgainstLinux = {})
    }

    @Test fun draftConflicts() = destination("58-draft-conflict", Screen.Files("d1"), dark = false, parent = R.string.runbook_title) {
        GuestFilesEditor(remember { EditorDraft().apply {
            startEditor("/root/app/config.ini", "/root/app/config.ini", "[app]\nport=8080\nlevel=info\n")
            text = "[app]\nport=8081\nlevel=debug\n"
            files.conflict = true
        } }, problem = "File changed outside the editor", compare = {}, reload = {})
    }
    @Test fun bookStart() = shot("60-runbook-start", dark = false) {
        RunbookPage(BookPage(BookCell("Scratchpad"), "Android shell", canRun = false))
    }
    @Test fun bookOutput() = shot("61-runbook-output", dark = false) {
        val cell = BookCell("Check storage", "df -h .")
        val result = BookResult("example", cell, stringResource(R.string.book_success),
            "Filesystem   Size  Used  Free\n/data         28G    9G   19G", false, true, false)
        RunbookPage(BookPage(cell, "Android shell", result,
            projects = listOf(BookCell("Debian Work", guest = "d1", directory = "/root/app"))))
    }
    private fun projectCell() = BookCell("Repository status", STATUS_CELL, guest = "d1", directory = "/root/app")
    @Test fun bookChain() = shot("62-runbook-project") {
        val cell = projectCell()
        RunbookPage(BookPage(cell, "Debian Work", saved = listOf(cell)))
    }
    @Test fun bookLinux() = shot("63-runbook-linux") {
        val cell = projectCell()
        val result = BookResult("example", cell, stringResource(R.string.book_success), "## main\n M main.kt\n?? src/notes.txt", false, true, false, released = true)
        RunbookPage(BookPage(cell, "Debian Work", result, saved = listOf(cell), keptCount = 1))
    }
    @Config(qualifiers = "ar-w320dp-h640dp-xhdpi")
    @Test fun bookArabic() = shot("64-runbook-arabic", rtl = true) {
        RunbookPage(BookPage(BookCell(stringResource(R.string.book_new_title)), stringResource(R.string.android_shell), canRun = false))
    }
    @Test fun bookDiff() = shot("65-runbook-diff") {
        val previous = BookResult("git", projectCell(), stringResource(R.string.book_success), "## main", false, true, false)
        val cell = projectCell().copy(title = "Unstaged changes", command = CHANGES_CELL)
        val result = BookResult("diff", cell, stringResource(R.string.book_success), " main.kt | 4 ++--\n 1 file changed, 2 insertions(+), 2 deletions(-)", false, true, false, released = true)
        RunbookPage(BookPage(cell, "Debian Work", result, saved = listOf(projectCell()), previous = listOf(previous), keptCount = 2))
    }

    @Test fun bookPrevious() = shot("66-runbook-edits", dark = false) {
        val original = BookCell("Count words", COUNT_CELL, "Hello from Android", showsArgument = true)
        val result = BookResult("c", original, stringResource(R.string.book_success), "3", false, true, true)
        RunbookPage(BookPage(original.copy(argument = "Try again"), "Android shell", result))
    }
    @Test fun bookFailure() = shot("67-runbook-repair") {
        val cell = projectCell()
        val result = BookResult("task", cell, stringResource(R.string.book_failed, 127),
            "sh: 1: git: not found", false, false, false, exitCode = 127)
        RunbookPage(BookPage(cell, "Debian Work", result))
    }
    @Test fun recoveredFile() = shot("68-recovery") {
        RecoveryGateContent("Debian Work", "/root/app/main.kt", true, R.string.recovery_unreadable, {}, {}, {})
    }
    @Test fun recoveredFileUnavailable() = shot("69-recovery-unreadable", dark = false) {
        RecoveryGateContent("Debian Work", null, true, R.string.recovery_unreadable, {}, {}, {}, modifiedAt = 1797451200000L)
    }

    @Test fun conflictReview() = shot("70-compare-local") {
        GuestFilesEditor(remember { EditorDraft().apply {
            startEditor("/root/app/config.ini", "/root/app/config.ini", "[app]\nport=8080\nlevel=info\n")
            text = "[app]\nport=8081\nlevel=debug\n"
            files.conflict = true
            files.review = DraftReview(this, "[app]\nport=9090\nlevel=info\n", 1797451200000L)
        } }, compare = {}, reload = {})
    }

    @Test fun keptRun() = shot("71-kept-results") {
        val cell = projectCell()
        val result = BookResult("example", cell, stringResource(R.string.book_success),
            "## main\n M main.kt\n?? src/notes.txt", false, true, false, exitCode = 0, time = "10:09", released = true)
        RunbookPage(BookPage(cell, "Debian Work", result, saved = listOf(cell),
            keptCount = 1, drafts = listOf(BookDraft("d1", "Debian Work", false, "config.ini", ready = true))))
    }
    @Test fun activeRun() = shot("72-active-run", dark = false) {
        val cell = projectCell().copy(title = "Run tests", command = "python3 -m unittest")
        val result = BookResult("build", cell, stringResource(R.string.book_live),
            "............", true, false, false, time = "10:12")
        RunbookPage(BookPage(cell, "Debian Work", result, occupied = true))
    }
    @Config(qualifiers = "ar-w320dp-h480dp-xhdpi")
    @Test fun largeArabicProject() = shot("73-arabic-project", dark = false, rtl = true) {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.35f)) {
            val cell = projectCell().copy(title = stringResource(R.string.book_git))
            RunbookPage(BookPage(cell, "ورشة التطوير", saved = listOf(cell)))
        }
    }
    @Config(qualifiers = "w820dp-h530dp-xhdpi")
    @Test fun landscapeProject() = shot("74-wide-project") {
        val cell = projectCell()
        val result = BookResult("error", cell, stringResource(R.string.book_failed, 128),
            "fatal: not a git repository", false, false, false, exitCode = 128)
        RunbookPage(BookPage(cell, "Debian Work", result, occupied = true))
    }
    @Config(qualifiers = "w360dp-h435dp-xhdpi")
    @Test fun typingRun() = shot("75-small-command", dark = false) {
        val cell = BookCell("Test report", "python3 -m unittest discover -s tests -p '*.py' -v",
            guest = "d1", directory = "/root/api")
        RunbookPage(BookPage(cell, "Debian Work"))
    }
    @Test fun resultExcerpt() = shot("76-excerpt", dark = false) {
        val cell = BookCell("Build report", "make test", guest = "d1", directory = "/root/api")
        val result = BookResult("report", cell, stringResource(R.string.book_success),
            "test_cache ... ok\ntest_store ... ok\n\nRan 460 tests in 2.411s\nOK",
            false, true, false, truncated = true, exitCode = 0, time = "10:12")
        RunbookPage(BookPage(cell, "Debian Work", result, occupied = true, heldCount = 1))
    }
    @Test fun openProjects() = shot("77-continue-project", dark = false) {
        val pending = listOf(BookDraft("d1", "Debian Work", true))
        RunbookPage(BookPage(BookCell("Scratchpad"), "Android shell", canRun = false, drafts = pending, paused = setOf(BookScope("d1","/root/app")),
            projects = listOf(BookCell("Debian Work", guest = "d1", directory = "/root/app"),
                BookCell("Ubuntu Lab", guest = "g1", directory = "/root/service"))))
    }

    @Test fun taskLibrary() = shot("78-task-library", dark = false) {
        Column(Modifier.fillMaxWidth().padding(18.dp)) {
            Text(stringResource(R.string.book_library), style = MaterialTheme.typography.headlineSmall)
            BookLibrary(projectCell(), listOf(debian),
                listOf(Recipe("status", "Repository status", "d1", "/root/app", STATUS_CELL),
                    Recipe("unit", "Unit tests", "d1", "/root/app", "python3 -m unittest")),
                listOf("ls -la", "pwd", COUNT_CELL), {}, {})
        }
    }

    private fun unitTestsCell() = projectCell().copy(title = "Unit tests", command = "python3 -m unittest")

    @Test fun freshProjectFolder() = shot("79-open-project", dark = false) {
        RunbookPage(BookPage(BookCell("Scratchpad", guest = "d1", directory = "/root/app"),
            "Debian Work", canRun = false, projects = listOf(BookCell("Android shell")),
            saved = listOf(unitTestsCell(), projectCell()), paused = setOf(BookScope(null))))
    }

    @Test fun newLinuxProject() = destination("80-debian-installed", Screen.Environments, dark = false, parent = R.string.runbook_title) {
        EnvironmentList(listOf(debian), emptyMap(), 0, emptyMap(), true, dismissError = {}, install = {}, restore = {},
            restoreDetails = {}, open = {}, files = {}, settings = {}, manageSessions = {}, action = { _, _ -> },
            cancel = {}, backups = {}, project = {})
    }

    @Test fun changedLines() = shot("81-project-patch") {
        val cell = projectCell().copy(title = "Changed lines", command = PATCH_CELL)
        val patch = "diff --git a/main.kt b/main.kt\n--- a/main.kt\n+++ b/main.kt\n@@ -3 +3 @@\n-val port = 8080\n+val port = 9090"
        val result = BookResult("patch", cell, stringResource(R.string.book_success), patch, false, true, false, exitCode = 0, fileHandoff = true)
        RunbookPage(BookPage(cell, "Debian Work", result, saved = listOf(projectCell()), occupied = true,
            heldCount = 1, keptCount = 2, previous = listOf(
                result.copy(cell = projectCell().copy(command = CHANGES_CELL), session = "stat", time = "10:10", fileHandoff = false),
                result.copy(cell = projectCell(), session = "status", time = "10:09", fileHandoff = false))))
    }

    @Test fun pinnedDraft() = shot("82-waiting-for-sessions", dark = false) {
        val cell = BookCell("Scratchpad", guest = "d1", directory = "/root/app")
        RunbookPage(BookPage(cell, "Debian Work", occupied = true, canRun = false,
            saved = listOf(unitTestsCell(), projectCell()),
            previous = listOf(
                BookResult("serve", projectCell().copy(title = "Dev server", command = "python3 -m http.server --bind 127.0.0.1"),
                    "Running", "", true, false, false, time = "10:31"),
                BookResult("tests", unitTestsCell(), "Complete · Exit 0", "OK", false, true, true,
                    exitCode = 0, time = "10:27", released = true)),
            drafts = listOf(BookDraft("d1", "Debian Work", false, "main.kt", waiting = 3))))
    }

    @Test fun matchedLine() = destination("83-patch-file", Screen.Files("d1"), parent = R.string.runbook_title) {
        val cell = projectCell().copy(command = PATCH_CELL)
        val diff = "diff --git a/main.kt b/main.kt\n--- a/main.kt\n+++ b/main.kt\n@@ -3 +3 @@\n-val port = 8080\n+val port = 9090"
        val spot = requireNotNull(PatchSpot.from(cell, diff))
        Column(Modifier.fillMaxSize()) {
            PatchShortcut(spot, {}, {})
            Box(Modifier.weight(1f)) {
                GuestFilesBrowser("/root/app", listOf(GuestFiles.Entry("src", true, false, 4096L, 1792281600000L),
                    GuestFiles.Entry("main.kt", false, false, 374L, 1792281600000L)), openProject = {})
            }
        }
    }

    @Test fun matchedSource() = destination("84-patch-editor", Screen.Files("d1"), parent = R.string.runbook_title) {
        val draft = remember { EditorDraft().apply {
            val text = "val title = 1\nval test = 0\nval port = 9090\n"
            startEditor("/root/app/main.kt", "/root/app/main.kt", text)
            files.offset = text.indexOf("val port")
        } }
        GuestFilesEditor(draft, notice = stringResource(R.string.patch_position, 3))
    }

    @Composable
    private fun gitReview(applied: Boolean = false, occupied: Boolean = false, failure: Boolean = false) {
        val guest = debian
        val plan = PackagePlan.imported(guest, "git curl")
        val output = when {
            failure -> "E: Unable to locate package git"
            applied -> "Setting up git …\nSetting up curl …"
            else -> "The following NEW packages will be installed:\n  curl git git-man\n0 upgraded, 3 newly installed, 0 to remove."
        }
        val item = PackageReviewTarget(guest.id, guest = guest, occupied = occupied,
            outcome = if (failure) "Package command exited 100" else "Complete", output = output)
        PackageReviewPanel(plan = plan, targets = listOf(item), applying = applied || failure, running = false,
            canApply = !occupied && !applied && !failure, dismiss = {}, apply = {}, stop = null,
            reviewSessions = {}, returnToCatalog = {}, reviewRefresh = {},
            returnToTask = {}, returnToTaskLabel = stringResource(R.string.git_return, stringResource(R.string.book_git)))
    }

    @Test fun packageInstallReview() = shot("85-package-review") { gitReview() }
    @Test fun packageInstallResult() = shot("86-package-result") { gitReview(applied = true) }
    @Test fun packageReviewBusy() = shot("87-package-blocked", dark = false) { gitReview(occupied = true) }
    @Config(sdk = [35], qualifiers = "ar-ldrtl-w360dp-h700dp-xhdpi")
    @Test fun packageFailed() = shot("88-package-failure", dark = false, rtl = true) { gitReview(failure = true) }

    @Composable private fun stagedMerge(phase: Int) {
        val draft = remember {
            EditorDraft().apply {
                startEditor("/root/app/config.ini", "/root/app/config.ini", "[app]\nport=8080\nlevel=info\n")
                text = "[app]\nport=8081\nlevel=debug\n"
                files.conflict = true
                val review = DraftReview(this, "[app]\nport=9090\nlevel=info\n", 1797451200000L)
                files.review = review
                val merge = requireNotNull(review.merge)
                merge.begin()
                if (phase >= 1) {
                    merge.choose(DraftSide.Linux)
                    merge.advance()
                }
                if (phase >= 2) check(review.useMerge(this, requireNotNull(merge.preview)))
            }
        }
        GuestFilesEditor(draft, compare = {}, reload = {})
    }

    @Test fun resolveLine() = destination("89-line-conflict", Screen.Files("d1")) { stagedMerge(0) }
    @Test fun mergedPreview() = destination("90-merged-preview", Screen.Files("d1")) { stagedMerge(1) }
    @Test fun mergeApplied() = destination("91-merged-draft", Screen.Files("d1")) { stagedMerge(2) }
    @Test fun ownersClosed() = shot("59-return-to-packages", dark = false) {
        OwnerSheetContent(debian.name, emptyList(), null, ToolReturn.from(Screen.Packages("d1"), "d1"),
            {}, {}, { _, _ -> }, {}, {})
    }

    @Test fun localReview() = destination("96-read-again", Screen.Packages("d1"), parent = R.string.runbook_title) {
        Column(Modifier.padding(16.dp)) {
            PackageRecoveryCard(PackageRecoveryStep.Read, "Debian Work · d1", busy = false, dismiss = {}, next = {})
        }
    }

    @Test fun readyReview() = destination("97-review-again", Screen.Packages("d1"), parent = R.string.runbook_title) {
        Column(Modifier.padding(16.dp)) {
            PackageRecoveryCard(PackageRecoveryStep.Review, null, busy = false, dismiss = {}, next = {})
        }
    }

    @Test fun loadedUnitTests() = shot("98-review-tests", dark = false) {
        RunbookPage(BookPage(unitTestsCell(), "Debian Work", saved = listOf(unitTestsCell(), projectCell())))
    }

    @Test fun returnedUnitTests() = shot("99-passing-tests", dark = false) {
        val task = unitTestsCell()
        val result = BookResult("tests", task, "Complete · Exit 0", "......\nRan 6 tests in 0.214s\n\nOK", false,
            true, true, exitCode = 0, time = "10:40")
        RunbookPage(BookPage(task, "Debian Work", result, saved = listOf(task, projectCell()),
            occupied = true, heldCount = 1))
    }
}
