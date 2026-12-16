// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import io.github.aqsama.fandroidterminal.runtime.linux.GuestPackage
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.aqsama.fandroidterminal.sessions.TerminalService
import io.github.aqsama.fandroidterminal.runtime.linux.PackageMetadata

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PackageScreen(service: TerminalService, initialTarget: String? = null, initialQuery: String = "", environmentsPage: () -> Unit, manageSessions: (String) -> Unit, vm: () -> Unit = {}, supported: Boolean = service.environments.supported) {
    val sessions by service.sessions.sessions.collectAsStateWithLifecycle()
    val environments by service.environments.environments.collectAsStateWithLifecycle()
    val snapshots by service.environments.packages.collectAsStateWithLifecycle()
    val progress by service.environments.progress.collectAsStateWithLifecycle()
    val outcomes by service.environments.packageResults.collectAsStateWithLifecycle()
    val batchBusy by service.environments.packageBatchRunning.collectAsStateWithLifecycle()
    val batchOutcomes by service.environments.packageBatchOutcomes.collectAsStateWithLifecycle()
    var batchOperation by remember { mutableStateOf("Install") }
    var batchReview by remember { mutableStateOf<Map<String, List<String>>?>(null) }
    val reviewed by service.environments.packageReview.collectAsStateWithLifecycle()
    val outputs by service.environments.packageOutput.collectAsStateWithLifecycle()
    var target by rememberSaveable { mutableStateOf(initialTarget) }
    var query by rememberSaveable { mutableStateOf(initialQuery) }
    var selected by rememberSaveable { mutableStateOf(listOf<String>()) }
    var filter by rememberSaveable { mutableStateOf("All") }
    var sort by rememberSaveable { mutableStateOf("Relevance") }
    var compact by rememberSaveable { mutableStateOf(false) }
    var details by rememberSaveable { mutableStateOf<String?>(null) }
    var limit by rememberSaveable { mutableIntStateOf(100) }
    var installing by rememberSaveable { mutableStateOf(false) }
    var importing by rememberSaveable { mutableStateOf(false) }
    var editingProfile by rememberSaveable { mutableStateOf<String?>(null) }
    var imported by rememberSaveable { mutableStateOf("") }
    var review by remember { mutableStateOf<Pair<String, List<String>>?>(null) }
    var repair by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val ready = environments.filter { it.ready }
    val targets = ready.filter { target == null || it.id == target }
    val targetsById = targets.associateBy { it.id }
    val blocked = sessions.mapNotNull { it.environmentId }.toSet()
    val targetLabels: List<Pair<String?, String>> = listOf(null to stringResource(R.string.routes_all_integrated)) + ready.map { it.id to it.name }
    fun chooseTarget(id: String?) {
        if (id == target) return
        // A selection from the previous scope must never appear in a new install plan.
        selected = emptyList()
        details = null
        review = null
        batchReview = null
        error = null
        target = id
        limit = 100
    }
    fun action(id: String, operation: String, names: List<String> = emptyList()) {
        try { service.environments.packageAction(id, service.sessions, operation, names); error = null }
        catch (e: Exception) { error = e.message }
    }
    // Walk each catalog once per selection change, off the UI thread. Retain only selected
    // rows, not a second complete index for every installed distribution.
    val selectionIndex by produceState<Map<String, GuestPackage>>(emptyMap(), snapshots, selected) {
        val requested = selected.toSet()
        value = emptyMap()
        if (requested.isNotEmpty()) value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            selectedRows(requested) { snapshots[it]?.packages.orEmpty() }
        }
    }
    fun selectionText(): String = selected.joinToString("\n") { key ->
        val id = key.substringBefore('|'); val name = key.substringAfter('|')
        val env = environments.firstOrNull { it.id == id }
        val row = selectionIndex[key]
        "$name\t${row?.installed ?: "—"} → ${row?.candidate ?: "—"}\t${row?.architecture.orEmpty()}\t${env?.name.orEmpty()} ${env?.distribution.orEmpty()} ${env?.release.orEmpty()}\t${row?.repository.orEmpty()}"
    }
    val catalogs by produceState<Map<String, List<GuestPackage>>>(emptyMap(), snapshots, query, filter, sort, target, environments) {
        if (query.isNotBlank()) kotlinx.coroutines.delay(120)
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { targets.associate { environment ->
            environment.id to io.github.aqsama.fandroidterminal.runtime.linux.PackageSearch.results(
                snapshots[environment.id]?.packages.orEmpty(), query, filter, sort)
        } }
    }
    val busy = progress.isNotEmpty() || batchBusy
    if (installing) InstallEnvironmentDialog("Debian ${environments.size + 1}", { installing = false }) { name, distribution ->
        service.environments.create(name, distribution)
    }
    val attempted = remember { mutableStateListOf<String>() }
    LaunchedEffect(target, busy, snapshots.size, blocked, environments, review, batchReview, importing) {
        if (!busy && review == null && batchReview == null && !importing) targets.firstOrNull { it.id !in snapshots && it.id !in attempted && sessions.none { session -> session.environmentId == it.id } }?.let {
            attempted += it.id; action(it.id, "Read")
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 820.dp).fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(top = 12.dp, bottom = 16.dp)) {
                if (ready.isNotEmpty()) item(key = "package_controls") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SettingsGroup {
                            ChoiceRow(stringResource(R.string.routes_integrated_linux), R.drawable.ic_environments, targetLabels,
                                target) { chooseTarget(it) }
                        }
                        if (target != null && targets.isEmpty()) {
                            Text(stringResource(R.string.package_target_unavailable), color = MaterialTheme.colorScheme.error)
                            TextButton(onClick = { chooseTarget(null) }) { Text(stringResource(R.string.routes_all_integrated)) }
                        }
                        if (targets.isNotEmpty()) {
                            OutlinedTextField(query, { query = it; sort = "Relevance"; limit = 100 }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                                shape = MaterialTheme.shapes.large, label = { Text(stringResource(R.string.search_packages)) }, placeholder = { Text(stringResource(R.string.package_search_hint)) },
                                leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) }, trailingIcon = if (query.isNotEmpty()) ({ IconButton({ query = ""; limit = 100 }) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.clear_search)) } }) else null)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf("All" to R.string.package_filter_all, "Installed" to R.string.package_filter_installed, "Updates" to R.string.package_filter_updates).forEach { (value, label) ->
                                        FilterChip(filter == value, { filter = value; limit = 100 }, label = { Text(stringResource(label)) }, leadingIcon = if (filter == value) ({ Icon(painterResource(R.drawable.ic_check), null, Modifier.size(16.dp)) }) else null)
                                    }
                                }
                                Box {
                                    var menu by remember { mutableStateOf(false) }
                                    IconButton({ menu = true }) { Icon(painterResource(R.drawable.ic_more), stringResource(R.string.package_actions)) }
                                    DropdownMenu(menu, { menu = false }) {
                                        listOf("Relevance" to R.string.package_sort_relevance, "AZ" to R.string.package_sort_az,
                                            "ZA" to R.string.package_sort_za, "Size" to R.string.package_sort_size).forEach { (value, label) ->
                                            DropdownMenuItem(text = { Text(stringResource(label)) },
                                                trailingIcon = if (sort == value) ({ Icon(painterResource(R.drawable.ic_check), null) }) else null,
                                                onClick = { sort = value; limit = 100; menu = false })
                                        }
                                        HorizontalDivider()
                                        DropdownMenuItem(text = { Text(stringResource(if (compact) R.string.package_show_detailed else R.string.package_show_compact)) },
                                            onClick = { compact = !compact; menu = false })
                                        DropdownMenuItem(text = { Text(stringResource(R.string.import_package_names)) },
                                            enabled = !busy && targets.size == 1 && targets.single().id !in blocked,
                                            onClick = { chooseTarget(targets.single().id); editingProfile = null; importing = true; menu = false })
                                        DropdownMenuItem(text = { Text(stringResource(R.string.package_batch_upgrade)) },
                                            enabled = targets.isNotEmpty() && !busy && targets.none { it.id in blocked }, onClick = {
                                                val plans = targets.associate { it.id to emptyList<String>() }
                                                try { service.environments.batchPackages(plans, service.sessions, "Review upgrades"); batchOperation = "Upgrade"; batchReview = plans }
                                                catch (e: Exception) { error = e.message }
                                                menu = false
                                            })
                                    }
                                }
                            }
                        }
                    }
                }
                error?.let { item(key = "package_error") { Text(operationLabel(it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) } }
                if (ready.isEmpty()) item {
                    if (!supported) {
                        FeatureEmptyState(R.drawable.ic_guest_vm, stringResource(R.string.routes_arm64_required),
                            stringResource(R.string.routes_package_unsupported_hint))
                        Button(vm, Modifier.fillMaxWidth()) {
                            Icon(painterResource(R.drawable.ic_guest_vm), null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.routes_open_alpine_vm))
                        }
                        Text(stringResource(R.string.routes_vm_package_choice),
                            Modifier.padding(horizontal = 12.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
                        TextButton(environmentsPage, Modifier.fillMaxWidth()) { Text(stringResource(R.string.manage_environments)) }
                    } else {
                        val canInstall = environments.size < 20
                        FeatureEmptyState(R.drawable.ic_list,
                            stringResource(if (environments.isEmpty()) R.string.routes_package_empty else R.string.routes_package_empty_pending),
                            stringResource(if (environments.isEmpty()) R.string.routes_package_empty_hint else R.string.routes_package_pending_hint))
                        if (canInstall) Button({ installing = true }, Modifier.fillMaxWidth(), enabled = !busy) {
                            Icon(painterResource(R.drawable.ic_add), null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.install_linux))
                        }
                        if (!canInstall || environments.isNotEmpty()) TextButton(environmentsPage, Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.manage_environments))
                        }
                        if (busy) Text(stringResource(R.string.operations_busy_hint), Modifier.padding(vertical = 8.dp),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(16.dp))
                        SettingsGroup { NavigationRow(R.drawable.ic_guest_vm, stringResource(R.string.routes_optional_vm),
                            stringResource(R.string.routes_vm_intro), vm) }
                    }
                }
                targets.forEach { environment ->
                    val canManage = !busy && environment.id !in blocked
                    val snapshot = snapshots[environment.id]
                    val ownedSessions = sessions.filter { it.environmentId == environment.id }
                    val sessionCount = ownedSessions.size
                    val matching = catalogs[environment.id].orEmpty()
                    item(key = environment.id) {
                        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    ContextBadge(environment.distribution)
                                    Column(Modifier.weight(1f)) {
                                        Text(environment.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        val status = when {
                                            sessionCount > 0 -> stringResource(if (snapshot == null) R.string.routes_catalog_locked else R.string.routes_browse_only)
                                            snapshot == null -> stringResource(R.string.package_cache_needed)
                                            else -> stringResource(R.string.package_catalog_count, matching.size)
                                        }
                                        Text(status, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    FilledTonalIconButton(enabled = canManage, onClick = { action(environment.id, if (snapshot == null) "Read" else "Refresh") }) {
                                        Icon(painterResource(if (snapshot == null) R.drawable.ic_download else R.drawable.ic_refresh), stringResource(if (snapshot == null) R.string.package_load else R.string.package_refresh))
                                    }
                                    Box {
                                        var menu by remember { mutableStateOf(false) }
                                        IconButton({ menu = true }) { Icon(painterResource(R.drawable.ic_more), stringResource(R.string.package_actions)) }
                                        DropdownMenu(menu, { menu = false }) {
                                            listOf("Read" to R.string.package_read, "Refresh" to R.string.package_refresh, "Repair" to R.string.package_repair).forEach { (operation, label) ->
                                                DropdownMenuItem(text = { Text(stringResource(label)) }, enabled = canManage, onClick = {
                                                    if (operation == "Repair") repair = environment.id else action(environment.id, operation)
                                                    menu = false
                                                })
                                            }
                                            DropdownMenuItem(text = { Text(stringResource(R.string.package_upgrade)) }, enabled = canManage && snapshot != null, onClick = { action(environment.id, "Review upgrades"); if (error == null) review = environment.id to emptyList(); menu = false })
                                        }
                                    }
                                }
                                if (sessionCount > 0) {
                                    Text(blockedSessionsLabel(sessionCount, ownedSessions.count { it.archived }), style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    TextButton({ manageSessions(environment.id) }) {
                                        Icon(painterResource(R.drawable.ic_terminal), null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                                        Text(reviewSessionLabel(sessionCount))
                                    }
                                }
                                if (snapshot == null && sessionCount == 0) Text(stringResource(R.string.package_catalog_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (filter == "Updates" && environment.distribution == "alpine") {
                                    Text(stringResource(R.string.package_alpine_full_update), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                val lastRead = snapshot?.readAt
                                if (lastRead != null) Text(stringResource(R.string.package_loaded_at, java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(lastRead))), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                val outcome = outcomes[environment.id]?.takeUnless { it == "Complete" }
                                outcome?.let { Text(operationLabel(it), style = MaterialTheme.typography.bodySmall) }
                                if (environment.provisioning.isNotBlank()) {
                                    Text(stringResource(R.string.provisioning_status, operationLabel(environment.provisioning), environment.packagePlan), style = MaterialTheme.typography.bodySmall)
                                    FlowRow {
                                        TextButton(enabled = canManage, onClick = { chooseTarget(environment.id); imported = environment.packagePlan; editingProfile = environment.id; importing = true }) { Text(stringResource(R.string.edit_label)) }
                                        TextButton(enabled = canManage, onClick = { try { service.environments.retryProvision(environment.id, service.sessions, environment.packagePlan) } catch (e: Exception) { error = e.message } }) { Text(stringResource(R.string.retry_label)) }
                                        TextButton(enabled = canManage, onClick = { try { service.environments.retryProvision(environment.id, service.sessions, null) } catch (e: Exception) { error = e.message } }) { Text(stringResource(R.string.profile_skip)) }
                                    }
                                }
                                if (environment.id in progress) {
                                    LinearProgressIndicator(Modifier.fillMaxWidth())
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(operationLabel(progress[environment.id].orEmpty()), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        TextButton({ service.environments.cancel(environment.id) }) { Text(stringResource(R.string.cancel_label)) }
                                    }
                                }
                                if (!outputs[environment.id].isNullOrEmpty()) {
                                    var showOutput by rememberSaveable(environment.id) { mutableStateOf(false) }
                                    TextButton({ showOutput = !showOutput }) { Icon(painterResource(R.drawable.ic_terminal), null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.package_output)) }
                                    AnimatedVisibility(showOutput) { SelectionContainer { Text(outputs[environment.id].orEmpty().takeLast(12000), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) } }
                                }
                            }
                        }
                        if (snapshot != null && environment.id in catalogs && matching.isEmpty()) {
                            Text(stringResource(if (query.isBlank()) R.string.package_filter_empty else R.string.package_empty),
                                Modifier.padding(horizontal = 12.dp, vertical = 14.dp), style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    items(matching.take(limit), key = { "${environment.id}|${it.name}|${it.architecture}" }) { row ->
                        val packageName = row.name + if (environment.distribution != "alpine" && row.architecture != "all") ":${row.architecture}" else ""
                        val key = "${environment.id}|$packageName"
                        Box(Modifier.animateItem()) { PackageCard(row, key in selected, compact, details == key, canManage,
                            select = { checked -> selected = if (!checked) selected - key else if (selected.size < 100) selected + key else selected },
                            expand = { details = if (details == key) null else key },
                            loadDetails = if (environment.distribution != "alpine" && row.candidateInstalledBytes == null && sessions.none { it.environmentId == environment.id }) ({ action(environment.id, "Details", listOf(packageName)) }) else null) }
                    }
                    if (matching.size > limit) item { FilledTonalButton({ limit += 100 }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.package_more, matching.size - limit)) } }
                }
            }
            AnimatedVisibility(selected.isNotEmpty()) {
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer) {
                    Column(Modifier.fillMaxWidth().heightIn(max = 188.dp).verticalScroll(rememberScrollState()).padding(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton({ selected = emptyList() }) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.clear_selection)) }
                            Text(stringResource(R.string.package_selected_count, selected.size), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                            IconButton({
                                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Packages", selectionText()))
                            }) { Icon(painterResource(R.drawable.ic_copy), stringResource(R.string.copy_label)) }
                            IconButton({ context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, selectionText()), null)) }) { Icon(painterResource(R.drawable.ic_share), stringResource(R.string.share_label)) }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("Upgrade" to R.string.package_review_selected_updates, "Remove" to R.string.package_remove_review).forEach { (operation, label) ->
                                val eligible = selected.filter { key ->
                                    val id = key.substringBefore('|')
                                    if (id in blocked || id !in targetsById ||
                                        operation == "Upgrade" && targetsById[id]?.distribution == "alpine") return@filter false
                                    selectionIndex[key]?.let { row -> row.installed != null && (operation != "Upgrade" || row.updateAvailable) } == true
                                }
                                OutlinedButton(enabled = !busy && eligible.isNotEmpty(), onClick = {
                                    val plans = eligible.groupBy({ it.substringBefore('|') }, { it.substringAfter('|') })
                                    try {
                                        service.environments.batchPackages(plans, service.sessions, if (operation == "Remove") "Review removal" else "Review upgrades")
                                        batchOperation = operation; batchReview = plans
                                    } catch (e: Exception) { error = e.message }
                                }) { Text(stringResource(label)) }
                            }
                        }
                        if (selected.any { key -> key.substringBefore('|') in blocked }) {
                            Text(stringResource(R.string.package_close_sessions), style = MaterialTheme.typography.bodySmall)
                        }
                        Button(enabled = !busy && selected.isNotEmpty() && selected.all { key ->
                            val id = key.substringBefore('|')
                            id !in blocked && id in targetsById
                        }, onClick = {
                            val plans = selected.groupBy({ it.substringBefore('|') }, { it.substringAfter('|') })
                            try { service.environments.batchPackages(plans, service.sessions, "Review"); batchOperation = "Install"; batchReview = plans } catch (e: Exception) { error = e.message }
                        }, modifier = Modifier.fillMaxWidth()) { Icon(painterResource(R.drawable.ic_download), null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.package_review_install, selected.size)) }
                    }
                }
            }
        }
    }
    repair?.let { id ->
        Prompt(stringResource(R.string.package_repair), label = "",
            message = stringResource(R.string.package_repair_warning, environments.firstOrNull { it.id == id }?.name ?: id),
            confirm = stringResource(R.string.continue_label), dismiss = { repair = null }) {
            require(!busy && id !in blocked && id in targetsById) { resources.getString(R.string.package_close_sessions) }
            action(id, "Repair")
        }
    }
    if (importing) AlertDialog(onDismissRequest = { importing = false }, title = { Text(stringResource(R.string.import_package_names)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.package_import_help))
            OutlinedTextField(imported, { if (it.length <= 16384) imported = it; error = null }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.import_package_names)) }, minLines = 2, maxLines = 6,
                textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
            error?.let { Text(operationLabel(it), color = MaterialTheme.colorScheme.error) }
        } },
        confirmButton = { TextButton(onClick = {
            try {
                val id = target ?: error(resources.getString(R.string.package_choose_target))
                require(id in targetsById) { resources.getString(R.string.package_target_unavailable) }
                require(!busy && id !in blocked) { resources.getString(R.string.package_close_sessions) }
                val names = PackageMetadata.importNames(imported)
                require(names.isNotEmpty() || editingProfile == id) { resources.getString(R.string.package_import_empty) }
                if (editingProfile == id) service.environments.retryProvision(id, service.sessions, names.joinToString(" "))
                else selected = names.map { "$id|$it" }
                importing = false; error = null; editingProfile = null
            } catch (e: Exception) { error = e.message }
        }) { Text(stringResource(R.string.save_label)) } }, dismissButton = { TextButton({ importing = false }) { Text(stringResource(R.string.cancel_label)) } })
    review?.let { (id, names) ->
        AlertDialog(onDismissRequest = { review = null }, title = { Text(stringResource(R.string.package_review_title, environments.firstOrNull { it.id == id }?.name ?: id)) },
            text = { LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Text(stringResource(R.string.package_operation_warning)) }
                if (id in progress) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                else if (reviewed[id] != names) item { Text(operationLabel(outcomes[id].orEmpty()), color = MaterialTheme.colorScheme.error) }
                item { SelectionContainer { Text(outputs[id].orEmpty(), fontFamily = FontFamily.Monospace) } }
            } },
            confirmButton = { TextButton(enabled = progress.isEmpty() && !batchBusy && id in targetsById && id !in blocked && reviewed[id] == names, onClick = {
                action(id, if (names.isEmpty()) "Upgrade" else "Install", names); review = null
            }) { Text(stringResource(if (names.isEmpty()) R.string.package_apply_updates else R.string.package_apply_install)) } }, dismissButton = { TextButton({ review = null }) { Text(stringResource(R.string.cancel_label)) } })
    }
    batchReview?.let { plans ->
        AlertDialog(onDismissRequest = { batchReview = null }, title = { Text(stringResource(when (batchOperation) { "Remove" -> R.string.package_remove_review; "Upgrade" -> R.string.package_batch_upgrade; else -> R.string.package_batch_review })) },
            text = { LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item { Text(stringResource(R.string.package_operation_warning)) }
                if (batchBusy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                plans.forEach { (id, names) -> item {
                    Text(environments.firstOrNull { it.id == id }?.name ?: id, style = MaterialTheme.typography.titleMedium)
                    if (names.isNotEmpty()) Text(names.joinToString(" "), style = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
                    else Text(stringResource(R.string.package_all_updates))
                    Text(operationLabel(batchOutcomes[id].orEmpty()))
                    SelectionContainer { Text(outputs[id].orEmpty(), fontFamily = FontFamily.Monospace) }
                } }
            } },
            confirmButton = { TextButton(enabled = !batchBusy && progress.isEmpty() && plans.all { (id, names) -> id in targetsById && id !in blocked && reviewed[id] == names }, onClick = {
                try { service.environments.batchPackages(plans, service.sessions, batchOperation); batchReview = null }
                catch (e: Exception) { error = e.message }
            }) { Text(stringResource(when (batchOperation) { "Remove" -> R.string.package_apply_remove; "Upgrade" -> R.string.package_apply_updates; else -> R.string.package_apply_install })) } },
            dismissButton = { TextButton({ batchReview = null }) { Text(stringResource(R.string.cancel_label)) } })
    }

}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PackageCard(row: GuestPackage, selected: Boolean, compact: Boolean, expanded: Boolean, canLoad: Boolean,
    select: (Boolean) -> Unit, expand: () -> Unit, loadDetails: (() -> Unit)? = null) {
    val status = when { row.updateAvailable -> R.string.package_update_available; row.installed != null -> R.string.package_filter_installed; else -> R.string.package_available }
    val tint = when { row.updateAvailable -> MaterialTheme.colorScheme.tertiary; row.installed != null -> MaterialTheme.colorScheme.primary; else -> MaterialTheme.colorScheme.onSurfaceVariant }
    Surface(shape = MaterialTheme.shapes.medium, color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.animateContentSize()) {
            Row(Modifier.fillMaxWidth().clickable(onClick = expand).padding(end = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(selected, select, modifier = Modifier.semantics { contentDescription = row.name })
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(row.name, style = MaterialTheme.typography.titleSmall.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!compact && !expanded) Text(row.description.ifBlank { row.candidate ?: row.installed ?: "—" }.substringBefore('\n'), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(painterResource(if (row.updateAvailable) R.drawable.ic_refresh else if (row.installed != null) R.drawable.ic_check else R.drawable.ic_download), null, Modifier.size(14.dp), tint = tint)
                        Text(stringResource(status), color = tint, style = MaterialTheme.typography.labelSmall)
                        if (!compact && !expanded) Text(row.architecture, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Icon(painterResource(if (expanded) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down), null, Modifier.padding(start = 6.dp).size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            AnimatedVisibility(expanded) {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    HorizontalDivider()
                    loadDetails?.let { load -> TextButton(enabled = canLoad, onClick = load) { Icon(painterResource(R.drawable.ic_download), null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.package_load_details)) } }
                    SelectionContainer { Text(row.description.ifBlank { stringResource(R.string.package_description_missing) }, style = MaterialTheme.typography.bodyMedium) }
                    Text(stringResource(R.string.package_versions, row.installed ?: "—", row.candidate ?: "—"), style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr))
                    Text(ltr(listOf(row.architecture, row.repository).filter(String::isNotBlank).joinToString(" · ")),
                        style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.package_install_size) + ": " + (row.installedBytes?.let { android.text.format.Formatter.formatShortFileSize(LocalContext.current, it) } ?: stringResource(R.string.package_size_unknown)), style = MaterialTheme.typography.labelMedium)
                    row.candidateInstalledBytes?.let { Text(stringResource(R.string.package_candidate_size) + ": " + android.text.format.Formatter.formatShortFileSize(LocalContext.current, it), style = MaterialTheme.typography.labelMedium) }
                    row.downloadBytes?.let { Text(stringResource(R.string.package_download_size) + ": " + android.text.format.Formatter.formatShortFileSize(LocalContext.current, it), style = MaterialTheme.typography.labelMedium) }
                }
            }
        }
    }
}
