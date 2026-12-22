// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.text.NumberFormat
import androidx.compose.ui.platform.LocalConfiguration
import kotlinx.coroutines.launch

/** All actions require a foreground tap. None are callable by guests or terminal escape sequences. */
@Composable
internal fun DeviceToolsScreen(
    onBack: () -> Unit,
    display: DeviceWindowControls = rememberDeviceWindowControls(),
    terminalKeepAwake: Boolean = false,
) {
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val notices = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    fun notify(message: Int, returnAction: Boolean = false) {
        scope.launch {
            notices.currentSnackbarData?.dismiss()
            val result = notices.showSnackbar(
                resources.getString(message),
                actionLabel = if (returnAction) resources.getString(R.string.back_label) else null,
                duration = SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) onBack()
        }
    }
    fun openPanel(action: String, fallback: String) {
        runCatching { context.startActivity(Intent(action)) }
            .recoverCatching { context.startActivity(Intent(fallback)) }
            .onFailure { notify(R.string.device_panel_failed) }
    }
    Box(Modifier.fillMaxSize()) {
        SettingsColumn {
            BatteryPanel { reading ->
                runCatching {
                    val clipboard = requireNotNull(context.getSystemService(ClipboardManager::class.java))
                    clipboard.setPrimaryClip(ClipData.newPlainText("battery.json", reading.toJson()))
                }.onSuccess { notify(R.string.device_copied, returnAction = true) }
                    .onFailure { notify(R.string.device_copy_failed) }
            }
            DisplayControls(display, terminalKeepAwake) { notify(it) }
            SettingsGroup(stringResource(R.string.device_hardware)) {
                DeviceTorch { notify(it) }
                val vibrator = remember(context) { deviceVibrator(context) }
                val canVibrate = remember(vibrator) { vibrator?.hasVibrator() == true }
                DeviceAction(
                    R.drawable.ic_bell, R.string.device_vibrate,
                    if (canVibrate) R.string.device_vibration_help else R.string.device_vibration_missing,
                    enabled = canVibrate,
                ) {
                    runCatching {
                        requireNotNull(vibrator).vibrate(VibrationEffect.createOneShot(180L, VibrationEffect.DEFAULT_AMPLITUDE))
                    }.onFailure { notify(R.string.device_vibration_failed) }
                }
            }
            SettingsGroup(stringResource(R.string.device_panels)) {
                SessionNotifications { notify(R.string.device_panel_failed) }
                NavigationRow(R.drawable.ic_android, stringResource(R.string.device_network), stringResource(R.string.device_network_help)) {
                    openPanel(Settings.Panel.ACTION_INTERNET_CONNECTIVITY, Settings.ACTION_WIRELESS_SETTINGS)
                }
                NavigationRow(R.drawable.ic_bell, stringResource(R.string.device_volume), stringResource(R.string.device_volume_help)) {
                    openPanel(Settings.Panel.ACTION_VOLUME, Settings.ACTION_SOUND_SETTINGS)
                }
            }
            Text(stringResource(R.string.device_boundary), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp))
        }
        SnackbarHost(notices, Modifier.align(Alignment.BottomCenter))
    }
}

@Suppress("DEPRECATION")
private fun deviceVibrator(context: Context): Vibrator? =
    if (Build.VERSION.SDK_INT >= 31) context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    else context.getSystemService(Vibrator::class.java)

@Composable
internal fun DeviceAction(icon: Int, title: Int, detail: Int, enabled: Boolean = true, onClick: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        leadingContent = { RowIcon(icon) },
        headlineContent = { Text(stringResource(title), style = MaterialTheme.typography.titleMedium) },
        supportingContent = { Text(stringResource(detail)) },
        trailingContent = if (enabled) ({ Icon(painterResource(R.drawable.ic_chevron), null) }) else null,
    )
}

private fun Intent.batteryReading(): DeviceBattery {
    fun value(key: String) = getIntExtra(key, Int.MIN_VALUE).takeUnless { it == Int.MIN_VALUE }
    val status = when (value(BatteryManager.EXTRA_STATUS)) {
        BatteryManager.BATTERY_STATUS_CHARGING -> DeviceBattery.Status.CHARGING
        BatteryManager.BATTERY_STATUS_DISCHARGING -> DeviceBattery.Status.DISCHARGING
        BatteryManager.BATTERY_STATUS_NOT_CHARGING -> DeviceBattery.Status.NOT_CHARGING
        BatteryManager.BATTERY_STATUS_FULL -> DeviceBattery.Status.FULL
        else -> DeviceBattery.Status.UNKNOWN
    }
    return DeviceBattery.reading(
        value(BatteryManager.EXTRA_LEVEL) ?: -1, value(BatteryManager.EXTRA_SCALE) ?: -1,
        status, value(BatteryManager.EXTRA_VOLTAGE), value(BatteryManager.EXTRA_TEMPERATURE),
    )
}

@Composable
private fun BatteryPanel(copy: (DeviceBattery) -> Unit) {
    val context = LocalContext.current
    var reading by remember { mutableStateOf<DeviceBattery?>(null) }
    LifecycleResumeEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_BATTERY_CHANGED) reading = intent.batteryReading()
            }
        }
        val registration = runCatching {
            ContextCompat.registerReceiver(context, receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        reading = registration.getOrNull()?.batteryReading()
        onPauseOrDispose {
            if (registration.isSuccess) context.unregisterReceiver(receiver)
        }
    }
    val locale = LocalConfiguration.current.locales[0]
    val snapshot = reading
    val level = snapshot?.percent
    val state = when (snapshot?.status) {
        DeviceBattery.Status.CHARGING -> R.string.device_charging
        DeviceBattery.Status.DISCHARGING -> R.string.device_discharging
        DeviceBattery.Status.NOT_CHARGING -> R.string.device_not_charging
        DeviceBattery.Status.FULL -> R.string.device_full
        else -> R.string.device_unknown
    }
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.device_battery), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(level?.let { NumberFormat.getPercentInstance(locale).format(it / 100.0) } ?: "—",
                    style = MaterialTheme.typography.displaySmall, fontFamily = FontFamily.Monospace)
                Text(stringResource(state), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            }
            if (level != null) LinearProgressIndicator(
                progress = { level / 100f }, modifier = Modifier.fillMaxWidth(),
                color = if (level < 15 && snapshot.status != DeviceBattery.Status.CHARGING) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.primary,
            )
            val metrics = listOfNotNull(
                snapshot?.temperatureTenthsC?.let { ltr("%.1f °C".format(locale, it / 10.0)) },
                snapshot?.voltageMv?.let { ltr("%.2f V".format(locale, it / 1000.0)) },
            )
            if (metrics.isNotEmpty()) Text(metrics.joinToString("   ·   "), fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FilledTonalButton(enabled = snapshot != null, onClick = { snapshot?.let(copy) }) {
                Icon(painterResource(R.drawable.ic_copy), null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.device_copy_json))
            }
        }
    }
}

@Composable
private fun DisplayControls(display: DeviceWindowControls, terminalKeepAwake: Boolean, notify: (Int) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val brightnessTitle = stringResource(R.string.device_window_brightness)
    val brightness = display.brightness
    val brightnessValue = if (!display.canSetBrightness) stringResource(R.string.device_window_brightness_unavailable)
        else brightness?.let { NumberFormat.getPercentInstance(locale).format(it) }
            ?: stringResource(R.string.device_system_brightness)
    SettingsGroup(stringResource(R.string.device_display)) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 4.dp)) {
                Text(brightnessTitle, style = MaterialTheme.typography.titleMedium)
                Text(brightnessValue, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.device_window_brightness_scope), Modifier.padding(top = 5.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (display.canSetBrightness) {
                    // A pending drag is not a direct control API: apply only an explicit completed change.
                    var requested by remember(brightness) { mutableFloatStateOf(brightness ?: 0.5f) }
                    Slider(
                        value = requested, onValueChange = { requested = it },
                        onValueChangeFinished = {
                            if (!display.setBrightness(requested)) {
                                requested = display.brightness ?: 0.5f
                                notify(R.string.device_brightness_failed)
                            }
                        },
                        steps = 16, valueRange = DeviceWindowControls.MIN_BRIGHTNESS..1f,
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = brightnessTitle },
                    )
                    if (brightness != null) TextButton(onClick = {
                        if (!display.resetBrightness()) notify(R.string.device_brightness_failed)
                    }) { Text(stringResource(R.string.device_reset_brightness)) }
                }
            }
        }
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val active = display.keepAwakeActive
                Text(stringResource(R.string.device_awake_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(if (active) R.string.device_awake_active else R.string.device_awake_help),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (terminalKeepAwake) Text(stringResource(R.string.device_awake_terminal_preference), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (active) OutlinedButton(onClick = display::stopKeepAwake) {
                    Text(stringResource(R.string.device_awake_stop))
                } else FilledTonalButton(onClick = {
                    if (!display.startKeepAwake()) notify(R.string.device_awake_failed)
                }) { Text(stringResource(R.string.device_awake_start)) }
            }
        }
    }
}
