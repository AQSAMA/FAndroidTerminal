// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.aqsama.fandroidterminal.runtime.linux.GuestPackage
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxImages
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PackageSearchBar(
    query: String, filter: String, sort: String, compact: Boolean,
    search: (String) -> Unit, filterBy: (String) -> Unit, orderBy: (String) -> Unit, toggleDensity: () -> Unit,
) {
    val focus = LocalFocusManager.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(query, search, Modifier.fillMaxWidth(), singleLine = true, shape = MaterialTheme.shapes.large,
            label = { Text(stringResource(R.string.search_packages)) },
            placeholder = { Text(stringResource(R.string.package_search_hint)) },
            leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
            trailingIcon = if (query.isEmpty()) null else ({
                IconButton({ search("") }) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.clear_search)) }
            }),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("All" to R.string.package_filter_all, "Installed" to R.string.package_filter_installed,
                "Updates" to R.string.package_filter_updates).forEach { (value, label) ->
                FilterChip(filter == value, { filterBy(value) }, label = { Text(stringResource(label)) })
            }
            Box {
                var menu by remember { mutableStateOf(false) }
                IconButton({ menu = true }) { Icon(painterResource(R.drawable.ic_sort), stringResource(R.string.pkg_sort)) }
                DropdownMenu(menu, { menu = false }) {
                    listOf("Relevance" to R.string.package_sort_relevance, "AZ" to R.string.package_sort_az,
                        "ZA" to R.string.package_sort_za, "Size" to R.string.package_sort_size).forEach { (value, label) ->
                        DropdownMenuItem(text = { Text(stringResource(label)) }, modifier = Modifier.semantics { selected = sort == value },
                            trailingIcon = if (sort == value) ({ Icon(painterResource(R.drawable.ic_check), null) }) else null,
                            onClick = { orderBy(value); menu = false })
                    }
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text(stringResource(if (compact) R.string.package_show_detailed else R.string.package_show_compact)) },
                        onClick = { toggleDensity(); menu = false })
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PackageCatalogHeader(
    guest: LinuxEnvironment, owners: Int, archived: Int, readAt: Long?, refreshedAt: Long?,
    matches: Int?, busy: Boolean, showUpdates: Boolean, needsRead: Boolean = false, onAction: (PackageCatalogAction) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val image = LinuxImages.get(guest.distribution)
    val locked = owners > 0
    Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (LocalDensity.current.fontScale <= 1.3f) ContextBadge(guest.distribution, small = true)
                Column(Modifier.weight(1f)) {
                    Text(guest.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                    SettingsHint(ltr("${image.name} ${guest.release} · ${image.packageManager}"))
                }
                if (!locked) {
                    var open by remember { mutableStateOf(false) }
                    Box {
                        IconButton({ open = true }, enabled = !busy) {
                            Icon(painterResource(R.drawable.ic_more), stringResource(R.string.pkg_manager, guest.name))
                        }
                        DropdownMenu(open, { open = false }) {
                            listOf(PackageCatalogAction.Import to R.string.import_package_names,
                                PackageCatalogAction.ReviewAll to R.string.package_upgrade,
                                PackageCatalogAction.Repair to R.string.package_repair).forEach { (action, label) ->
                                DropdownMenuItem(text = { Text(stringResource(label)) },
                                    enabled = !busy, onClick = { open = false; onAction(action) })
                            }
                        }
                    }
                }
            }
            if (readAt != null) {
                val dates = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                val count = matches?.let { stringResource(R.string.package_catalog_count, it) }
                val read = stringResource(R.string.package_loaded_at, dates.format(Date(readAt)))
                SettingsHint(listOfNotNull(count, read).joinToString(" · "))
                refreshedAt?.let { SettingsHint(stringResource(R.string.pkg_refreshed, dates.format(Date(it)))) }
            }
            if (locked) {
                Text(stringResource(if (readAt == null) R.string.routes_catalog_locked else R.string.routes_browse_only),
                    style = MaterialTheme.typography.labelLarge, color = colors.primary)
                Text(stringResource(if (readAt == null) R.string.pkg_locked else R.string.pkg_cached),
                    style = MaterialTheme.typography.bodyMedium)
                SettingsHint(blockedSessionsLabel(owners, archived))
                FilledTonalButton({ onAction(PackageCatalogAction.ReviewSessions) }, Modifier.heightIn(min = 48.dp)) {
                    Icon(painterResource(R.drawable.ic_terminal), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(reviewSessionLabel(owners))
                }
            } else {
                if (readAt == null) SettingsHint(stringResource(R.string.pkg_local_help))
                else if (needsRead) SettingsHint(stringResource(R.string.pkg_shelf_read))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({ onAction(PackageCatalogAction.Read) }, enabled = !busy) {
                        Text(stringResource(R.string.pkg_local))
                    }
                    TextButton({ onAction(PackageCatalogAction.Refresh) }, enabled = !busy) {
                        Text(stringResource(R.string.pkg_download))
                    }
                }
                if (showUpdates) {
                    if (guest.distribution == "alpine") SettingsHint(stringResource(R.string.package_alpine_full_update))
                    OutlinedButton({ onAction(PackageCatalogAction.ReviewAll) }, enabled = !busy) {
                        Text(stringResource(R.string.package_upgrade))
                    }
                }
            }
            if (guest.provisioning.isNotBlank()) {
                SettingsHint(stringResource(R.string.provisioning_status, operationLabel(guest.provisioning), ltr(guest.packagePlan)))
                if (!locked) TextButton({ onAction(PackageCatalogAction.Profile) }, enabled = !busy) {
                    Text(stringResource(R.string.pkg_profile))
                }
            }
        }
    }
}

/** Expanding and selecting never start a guest process, even on an uncached detail. */
@Composable
internal fun PackageCard(
    row: GuestPackage, selected: Boolean, compact: Boolean, expanded: Boolean, canLoad: Boolean,
    select: (Boolean) -> Unit, expand: () -> Unit, loadDetails: (() -> Unit)? = null,
    review: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val state = stringResource(if (expanded) R.string.keys_row_expanded_state else R.string.keys_row_collapsed_state)
    val description = stringResource(if (selected) R.string.pkg_remove_item else R.string.pkg_choose, ltr(row.name))
    val status = when {
        row.updateAvailable -> R.string.package_update_available
        row.installed != null -> R.string.package_filter_installed
        else -> R.string.package_available
    }
    Surface(shape = MaterialTheme.shapes.medium, color = if (selected) colors.secondaryContainer else colors.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(selected, select, modifier = Modifier.semantics { contentDescription = description })
                Row(Modifier.weight(1f).heightIn(min = 52.dp).semantics { stateDescription = state }
                    .clickable(role = Role.Button, onClickLabel = stringResource(R.string.package_details), onClick = expand)
                    .padding(vertical = 8.dp, horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(row.name, style = MaterialTheme.typography.titleSmall.copy(
                            fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr),
                            maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
                        val version = if (row.updateAvailable && row.installed != null && row.candidate != null)
                            "${row.installed} → ${row.candidate}" else row.installed ?: row.candidate
                        val spec = listOfNotNull(row.architecture, version).joinToString(" · ")
                        Text(stringResource(status) + " · " + ltr(spec),
                            color = if (row.updateAvailable) colors.tertiary else colors.onSurfaceVariant,
                            style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (!compact && !expanded && row.description.isNotBlank()) {
                            Text(row.description.substringBefore('\n'), style = MaterialTheme.typography.bodySmall,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Icon(painterResource(if (expanded) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down),
                        null, Modifier.padding(6.dp).size(18.dp), tint = colors.onSurfaceVariant)
                }
            }
            if (expanded) {
                Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    HorizontalDivider()
                    review?.let {
                        FilledTonalButton(it, enabled = canLoad) {
                            Text(stringResource(if (row.installed == null) R.string.pkg_review_install else R.string.pkg_review_update))
                        }
                    }
                    val repository = if (row.repository == "Configured apk repositories")
                        stringResource(R.string.pkg_apk_repos) else ltr(row.repository)
                    Text(stringResource(R.string.package_versions, ltr(row.installed ?: "—"), ltr(row.candidate ?: "—")),
                        style = MaterialTheme.typography.bodyMedium)
                    SettingsHint(ltr(row.architecture) + " · " + repository)
                    val context = LocalContext.current
                    fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)
                    if (row.installed != null) SettingsHint(stringResource(R.string.pkg_current_size) + ": " +
                        (row.installedBytes?.let(::size) ?: stringResource(R.string.package_size_unknown)))
                    row.candidateInstalledBytes?.let { SettingsHint(stringResource(R.string.package_candidate_size) + ": " + size(it)) }
                    row.downloadBytes?.let { SettingsHint(stringResource(R.string.package_download_size) + ": " + size(it)) }
                    loadDetails?.let {
                        TextButton(it, enabled = canLoad) { Text(stringResource(R.string.package_load_details)) }
                    }
                    SelectionContainer {
                        Text(row.description.ifBlank { stringResource(R.string.pkg_no_description) },
                            style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}
