// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuickKeyEditor(keys: List<String>, change: (List<String>) -> Unit) {
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    Text(stringResource(R.string.keys_preview_help), style = MaterialTheme.typography.bodyMedium)
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().animateContentSize().padding(12.dp)) {
            Text(stringResource(R.string.quick_controls), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
            CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
            keys.chunked(7).forEach { row ->
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    row.forEach { name -> FilterChip(selected == name, { selected = if (selected == name) null else name }, label = { Text(name) }) }
                }
            }
            }
            if (keys.isEmpty()) Text(stringResource(R.string.settings_no_keys))
        }
    }
    selected?.takeIf { it in keys }?.let { name ->
        val index = keys.indexOf(name)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = index > 0, onClick = { change(keys.toMutableList().apply { add(index - 1, removeAt(index)) }) }) { Text(stringResource(R.string.key_move_before)) }
            OutlinedButton(enabled = index < keys.lastIndex, onClick = { change(keys.toMutableList().apply { add(index + 1, removeAt(index)) }) }) { Text(stringResource(R.string.key_move_after)) }
            TextButton({ change(keys - name); selected = null }) { Text(stringResource(R.string.delete_menu)) }
        }
    }
    Text(stringResource(R.string.keys_available, keys.size), style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Preferences.supportedKeys.filter { it !in keys }.forEach { name ->
            SuggestionChip(enabled = keys.size < 16, onClick = { change(keys + name); selected = name }, label = { Text("+ $name") })
        }
    }
    Text(stringResource(R.string.settings_modifier_help), style = MaterialTheme.typography.bodySmall)
    TextButton({ change("Esc / - Home Up End PgUp Tab Ctrl Alt Left Down Right PgDn".split(' ')); selected = null }) { Text(stringResource(R.string.settings_reset_keys)) }
}
