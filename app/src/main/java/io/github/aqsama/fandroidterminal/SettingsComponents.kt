// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.aqsama.fandroidterminal.designsystem.ConnectedGroup

/** Isolate paths, commands and build identifiers in localized sentences. */
internal fun ltr(value: String) = "\u2066$value\u2069"

@Composable
internal fun SettingsColumn(horizontalPadding: Dp = 16.dp, content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        val compact = maxHeight < 420.dp
        val margin = if (maxWidth < 360.dp) minOf(12.dp, horizontalPadding) else horizontalPadding
        Column(
            Modifier.widthIn(max = 720.dp).fillMaxSize().verticalScroll(rememberScrollState())
                .padding(start = margin, end = margin, top = if (compact) 6.dp else 14.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 14.dp else 20.dp),
            content = content,
        )
    }
}

@Composable
internal fun SettingsHeading(title: String, icon: Int? = null) {
    Row(Modifier.padding(start = 4.dp).semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (icon != null) Icon(painterResource(icon), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
internal fun SettingsHint(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun SettingsGroup(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (title != null) SettingsHeading(title)
        ConnectedGroup(Modifier.fillMaxWidth(), content)
    }
}

@Composable
internal fun RowIcon(icon: Int) {
    Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.primary.copy(alpha = .10f)) {
        Icon(painterResource(icon), null, Modifier.padding(8.dp).size(20.dp), tint = MaterialTheme.colorScheme.primary)
    }
}

/** Reserve the trailing action, then give the label all remaining space, including the icon slot at large scales. */
@Composable
internal fun SettingsRow(
    title: String, modifier: Modifier = Modifier, summary: String? = null, icon: Int? = null,
    highlight: Boolean = false, enabled: Boolean = true, trailing: @Composable () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val scale = LocalDensity.current.fontScale
    Surface(color = colors.surfaceContainerLow) {
        Row(modifier.fillMaxWidth().heightIn(min = 56.dp)
            .padding(horizontal = if (scale > 1.2f) 12.dp else 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (icon != null && scale < 1.3f) RowIcon(icon)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium,
                    color = if (enabled) colors.onSurface else colors.onSurfaceVariant)
                if (!summary.isNullOrBlank()) {
                    if (highlight) Text(summary, style = MaterialTheme.typography.bodySmall, color = colors.primary)
                    else SettingsHint(summary)
                }
            }
            trailing()
        }
    }
}

@Composable
internal fun NavigationRow(icon: Int, title: String, summary: String? = null, onClick: () -> Unit) {
    SettingsRow(title, Modifier.clickable(role = Role.Button, onClick = onClick), summary, icon) {
        Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun SwitchRow(
    title: String, summary: String? = null, checked: Boolean, icon: Int? = null,
    enabled: Boolean = true, change: (Boolean) -> Unit,
) {
    SettingsRow(title, Modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = change),
        summary, icon,
        enabled = enabled) { Switch(checked, onCheckedChange = null, enabled = enabled) }
}

@Composable
internal fun <T> ChoiceRow(title: String, icon: Int?, choices: List<Pair<T, String>>, value: T, change: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val selectedLabel = choices.firstOrNull { it.first == value }?.second
    val state = stringResource(if (open) R.string.keys_row_expanded_state else R.string.keys_row_collapsed_state)
    Box {
        SettingsRow(title, summary = selectedLabel ?: stringResource(R.string.lab_unavailable), icon = icon,
            modifier = Modifier.semantics { stateDescription = state }
                .clickable(enabled = choices.isNotEmpty(), role = Role.DropdownList) { open = true },
            highlight = selectedLabel != null, enabled = choices.isNotEmpty()) {
            Icon(painterResource(if (open) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down), null)
        }
        DropdownMenu(open, { open = false }) {
            choices.forEach { (choice, label) ->
                DropdownMenuItem(text = { Text(label) }, modifier = Modifier.semantics { selected = choice == value },
                    onClick = { open = false; change(choice) },
                    trailingIcon = if (choice == value) ({ Icon(painterResource(R.drawable.ic_check), null) }) else null)
            }
        }
    }
}

/** Prefer connected buttons, but never truncate the very text needed to distinguish the options. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun <T> SegmentedRow(title: String, choices: List<Pair<T, String>>, value: T, change: (T) -> Unit) {
    val density = LocalDensity.current
    val measure = rememberTextMeasurer()
    val label = MaterialTheme.typography.labelLarge
    val longest = choices.maxOfOrNull { with(density) {
        measure.measure(it.second, style = label, softWrap = false).size.width.toDp()
    } } ?: 0.dp
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                if (maxWidth >= (longest + 46.dp) * choices.size) {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        choices.forEachIndexed { index, (choice, name) ->
                            SegmentedButton(value == choice, { change(choice) },
                                SegmentedButtonDefaults.itemShape(index, choices.size),
                                modifier = Modifier.heightIn(min = 48.dp)) { Text(name) }
                        }
                    }
                } else {
                    Column(Modifier.fillMaxWidth().selectableGroup()) {
                        choices.forEach { (choice, name) ->
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .selectable(choice == value, role = Role.RadioButton) { change(choice) },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                RadioButton(choice == value, onClick = null)
                                Text(name, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsPanel(title: String, icon: Int, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsHeading(title, icon)
        content()
    }
}

@Composable
internal fun SettingsDetails(title: String, content: @Composable ColumnScope.() -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val state = stringResource(if (open) R.string.keys_row_expanded_state else R.string.keys_row_collapsed_state)
    Column(Modifier.fillMaxWidth().semantics { isTraversalGroup = true }) {
        TextButton({ open = !open }, Modifier.fillMaxWidth().semantics { stateDescription = state }) {
            Text(title, Modifier.weight(1f))
            Icon(painterResource(if (open) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down), null)
        }
        AnimatedVisibility(open) { Column(verticalArrangement = Arrangement.spacedBy(12.dp), content = content) }
    }
}
