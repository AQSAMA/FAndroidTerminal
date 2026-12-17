// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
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
                .padding(start = margin, end = margin, top = if (compact) 4.dp else 10.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 16.dp),
            content = content,
        )
    }
}

@Composable
internal fun SettingsHeading(title: String, icon: Int? = null) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp).semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (icon != null) Icon(painterResource(icon), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary)
        HorizontalDivider(Modifier.weight(1f))
    }
}

@Composable
internal fun SettingsHint(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun SettingsGroup(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (title != null) SettingsHeading(title)
        ConnectedGroup(Modifier.fillMaxWidth(), content)
    }
}

@Composable
internal fun RowIcon(icon: Int) {
    Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.primary.copy(alpha = .10f)) {
        Icon(painterResource(icon), null, Modifier.padding(6.dp).size(20.dp), tint = MaterialTheme.colorScheme.primary)
    }
}

/** Reserve the trailing action, then give the label all remaining space, including the icon slot at large scales. */
@Composable
internal fun SettingsRow(
    title: String, modifier: Modifier = Modifier, summary: String? = null, icon: Int? = null,
    highlight: Boolean = false, enabled: Boolean = true,
    container: Color = MaterialTheme.colorScheme.surfaceContainerLow, trailing: @Composable () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val scale = LocalDensity.current.fontScale
    Surface(color = container) {
        Row(modifier.fillMaxWidth().heightIn(min = if (summary.isNullOrBlank()) 48.dp else 56.dp)
            .padding(horizontal = if (scale > 1.2f) 10.dp else 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (icon != null && scale < 1.3f) Icon(painterResource(icon), null, Modifier.size(22.dp),
                tint = if (enabled) colors.primary else colors.onSurfaceVariant)
            Column(Modifier.weight(1f)) {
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
    // Links read as a flat index. Reserve the connected tonal surfaces for controls.
    SettingsRow(title, Modifier.clickable(role = Role.Button, onClick = onClick), summary, icon,
        container = MaterialTheme.colorScheme.surface) {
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

/** The normal click and accessibility disclosure actions always operate on the same owner. */
@Composable
private fun Modifier.disclosure(open: Boolean, update: (Boolean) -> Unit): Modifier {
    val state = stringResource(if (open) R.string.keys_row_expanded_state else R.string.keys_row_collapsed_state)
    return semantics {
        stateDescription = state
        if (open) collapse { update(false); true } else expand { update(true); true }
    }
}

@Composable
private fun DisclosureIcon(open: Boolean) {
    Icon(painterResource(if (open) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down), null)
}

@Composable
internal fun <T> ChoiceRow(title: String, icon: Int?, choices: List<Pair<T, String>>, value: T, change: (T) -> Unit) {
    // A guest install, removal or restore can change the menu while it is showing.
    var open by remember(choices) { mutableStateOf(false) }
    val available = choices.isNotEmpty()
    val selectedLabel = choices.firstOrNull { it.first == value }?.second
    val action = Modifier.clickable(enabled = available, role = Role.DropdownList) { open = true }
    Box {
        SettingsRow(title, summary = selectedLabel ?: stringResource(R.string.lab_unavailable), icon = icon,
            modifier = if (available) action.disclosure(open) { open = it } else action,
            highlight = selectedLabel != null, enabled = available) {
            if (available) DisclosureIcon(open)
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

/** Choose from the actual localized labels. Selecting a different option needn't remeasure the set. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun <T> SegmentedRow(title: String, choices: List<Pair<T, String>>, value: T, change: (T) -> Unit) {
    val density = LocalDensity.current
    val measure = rememberTextMeasurer()
    val label = MaterialTheme.typography.labelLarge
    val cellWidth = remember(choices, density, measure, label) {
        val longest = choices.maxOfOrNull { (_, name) ->
            measure.measure(name, style = label, softWrap = false).size.width
        } ?: 0
        // Leave space for the checked icon on *any* choice, not just today's selection.
        maxOf(48.dp, with(density) { longest.toDp() } + 48.dp)
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                when {
                    choices.isEmpty() -> SettingsHint(stringResource(R.string.lab_unavailable))
                    choices.size > 1 && maxWidth >= cellWidth * choices.size -> {
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                            choices.forEachIndexed { index, (choice, name) ->
                                SegmentedButton(value == choice, { change(choice) },
                                    SegmentedButtonDefaults.itemShape(index, choices.size),
                                    modifier = Modifier.heightIn(min = 48.dp)) { Text(name, style = label) }
                            }
                        }
                    }
                    else -> {
                        // Four appearance sources often fit two across on phones. Never split an odd
                        // list into an uneven grid or ellipsize the labels at larger font scales.
                        val paired = choices.size >= 4 && choices.size % 2 == 0 && maxWidth >= cellWidth * 2
                        RadioChoices(choices, if (paired) 2 else 1, value, change)
                    }
                }
            }
        }
    }
}

@Composable
private fun <T> RadioChoices(choices: List<Pair<T, String>>, columns: Int, value: T, change: (T) -> Unit) {
    Column(Modifier.fillMaxWidth().selectableGroup().focusGroup()) {
        choices.chunked(columns).forEach { line ->
            Row(Modifier.fillMaxWidth()) {
                line.forEach { (choice, name) ->
                    Row(Modifier.weight(1f).heightIn(min = 48.dp)
                        .selectable(choice == value, role = Role.RadioButton) { change(choice) }
                        .padding(vertical = 4.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RadioButton(choice == value, onClick = null)
                        Text(name, style = if (columns == 1) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.labelLarge)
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
    Column(Modifier.fillMaxWidth().focusGroup().semantics { isTraversalGroup = true }) {
        TextButton({ open = !open }, Modifier.fillMaxWidth().heightIn(min = 48.dp).disclosure(open) { open = it }) {
            Text(title, Modifier.weight(1f))
            DisclosureIcon(open)
        }
        AnimatedVisibility(open) { Column(verticalArrangement = Arrangement.spacedBy(12.dp), content = content) }
    }
}
