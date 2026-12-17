// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.aqsama.fandroidterminal.runtime.linux.GuestPackage
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import io.github.aqsama.fandroidterminal.runtime.linux.PackageSearch
import io.github.aqsama.fandroidterminal.sessions.EnvironmentManager
import io.github.aqsama.fandroidterminal.sessions.TerminalService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Navigation restores browsing choices, never permission to run a package manager. */
@Composable
internal fun PackageScreen(
    service: TerminalService, initialTarget: String? = null, initialQuery: String = "",
    environmentsPage: () -> Unit, manageSessions: (String) -> Unit, vm: () -> Unit = {},
    supported: Boolean = service.environments.supported,
    manageSessionsWithQuery: ((String, String) -> Unit)? = null,
    changeScope: ((String?, String) -> Unit)? = null,
    shelf: PackageShelf = remember(service) { PackageShelf(service.sessions.generation) },
    current: () -> Boolean = { true },
    returnToTask: (() -> Unit)? = null,
    returnToTaskLabel: String? = null,
) {
    val manager = service.environments
    val generation = service.sessions.generation
    val environments by manager.environments.collectAsStateWithLifecycle()
    val sessions by service.sessions.sessions.collectAsStateWithLifecycle()
    val snapshots by manager.packages.collectAsStateWithLifecycle()
    val progress by manager.progress.collectAsStateWithLifecycle()
    val batch by manager.packageBatchRunning.collectAsStateWithLifecycle()
    val busy = progress.isNotEmpty() || batch
    val ready = environments.filter { it.ready }
    val owners = sessions.mapNotNull { it.environmentId }.groupingBy { it }.eachCount()

    var localTarget by remember(initialTarget) { mutableStateOf(initialTarget) }
    val target = localTarget
    var query by rememberSaveable { mutableStateOf(initialQuery.packageQuery()) }
    var filter by rememberSaveable { mutableStateOf("All") }
    var sort by rememberSaveable { mutableStateOf("Relevance") }
    var compact by rememberSaveable { mutableStateOf(false) }
    // Neither package keys nor permission to run a command belong in Android saved state.
    var detail by remember(generation, target) { mutableStateOf<String?>(null) }
    val selection = shelf.selection(generation, target)
    var basket by remember(generation, target) { mutableStateOf(false) }
    var installing by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var profile by rememberSaveable { mutableStateOf(false) }
    var repair by remember(generation, target) { mutableStateOf<LinuxEnvironment?>(null) }
    var preview by remember(generation, target) { mutableStateOf<PackagePlan?>(null) }
    var previewSource by remember(generation, target) { mutableStateOf<PackageReviewSource?>(null) }
    var recoveryCatalog by remember(generation, target) { mutableStateOf<String?>(null) }
    var refreshGuest by remember(generation, target) { mutableStateOf<LinuxEnvironment?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    val guests = ready.filter { target == null || it.id == target }.associateBy { it.id }
    val failed = stringResource(R.string.boundary_failed)
    val stale = stringResource(R.string.pkg_need_review)
    val changed = stringResource(R.string.pkg_shelf_changed)
    val limitMessage = stringResource(R.string.pkg_limit)
    val list = rememberLazyListState()
    if (manager.isLoaded) SideEffect {
        shelf.observe(generation, ready.mapTo(hashSetOf()) { it.id }, owners.keys, snapshots)
    }
    fun choose(id: String?) {
        if (id == target || !current()) return
        // The route owns the scope. An old rail destination must not restore
        // another guest's selection after returning from a different screen.
        if (changeScope != null) {
            changeScope(id, query)
            return
        }
        localTarget = id
        list.requestScrollToItem(0)
    }
    fun deselect(key: String) {
        if (!current()) return
        shelf.remove(generation, target, key)
        if (shelf.selection(generation, target).isEmpty()) basket = false
    }
    fun ownersFor(id: String) {
        basket = false
        if (manageSessionsWithQuery != null) manageSessionsWithQuery(id, query) else manageSessions(id)
    }
    fun attempt(work: () -> Unit): Boolean = try {
        work()
        true
    } catch (failure: Exception) {
        error = failure.message ?: failed
        false
    }

    // Recheck the live service at the click boundary as well as deriving button states.
    // The service independently validates admission, operation identity and each guest.
    fun submit(
        plan: PackagePlan, apply: Boolean = false, checks: Map<String, PackageCheck> = emptyMap(),
    ): Boolean = attempt {
        check(current()) { stale }
        val live = manager.environments.value.filter { it.id in guests }.associateBy { it.id }
        val occupied = service.sessions.sessions.value.mapNotNull { it.environmentId }.toSet()
        val working = manager.packageBatchRunning.value || manager.progress.value.isNotEmpty()
        if (apply) {
            check(preview === plan && plan.canApply(live, occupied, working,
                manager.packageReview.value, manager.packageBatchOutcomes.value)) { stale }
        } else check(plan.available(live, occupied, working)) { stale }
        manager.batchPackages(plan.groups, service.sessions, if (apply) plan.intent.apply else plan.intent.preview)
        if (!apply) {
            editing = null
            basket = false
            previewSource = PackageReviewSource(plan, shelf.selection(generation, target),
                live.filterKeys { it in plan.groups }, checks)
            preview = plan
        }
    }
    fun action(guest: LinuxEnvironment, command: PackageCatalogAction) {
        if (!current()) return
        val id = guest.id
        when (command) {
            PackageCatalogAction.Read -> attempt { manager.packageAction(id, service.sessions, "Read") }
            PackageCatalogAction.Refresh -> attempt { manager.packageAction(id, service.sessions, "Refresh") }
            PackageCatalogAction.ReviewSessions -> ownersFor(id)
            PackageCatalogAction.ReviewAll -> submit(PackagePlan.allUpdates(setOf(id)))
            PackageCatalogAction.Repair -> repair = guest
            PackageCatalogAction.Import, PackageCatalogAction.Profile -> {
                profile = command == PackageCatalogAction.Profile
                editing = id
            }
        }
    }

    val rememberedRecovery = shelf.recovery(generation, target)
    val recovery = rememberedRecovery?.takeIf { it.source.matches(guests, selection) }
    if (manager.isLoaded && rememberedRecovery != null && recovery == null) SideEffect {
        shelf.clearRecovery(generation, rememberedRecovery)
    }
    val recoveryGroups = recovery?.source?.plan?.groups.orEmpty().keys
    val lockedRecovery = recoveryGroups.firstOrNull { it in owners }
    val recoveryRead = recoveryGroups.firstOrNull { id ->
        recovery?.needsRead(id, snapshots[id], shelf.needsRead(generation, id, snapshots[id])) == true
    }
    var rechecked by remember(recovery, snapshots, guests, lockedRecovery, recoveryRead) { mutableStateOf<Boolean?>(null) }
    if (recovery != null && lockedRecovery == null && recoveryRead == null) {
        LaunchedEffect(recovery, snapshots, guests) {
            val matches = withContext(Dispatchers.Default) { recovery.rowsStillMatch(guests, snapshots) }
            if (current() && shelf.recovery(generation, target) === recovery && manager.packages.value === snapshots &&
                recovery.source.matches(manager.environments.value.filter { it.ready }.associateBy { it.id },
                    shelf.selection(generation, target))) {
                rechecked = matches
                if (!matches) {
                    shelf.clearRecovery(generation, recovery)
                    error = changed
                }
            }
        }
    }
    fun recoveryIsCurrent(recovery: PackageRecovery): Boolean = current() &&
        shelf.recovery(generation, target) === recovery &&
        recovery.source.matches(manager.environments.value.filter { it.ready }.associateBy { it.id },
            shelf.selection(generation, target))

    // A changed search starts with no matches, never stale actionable rows. Only
    // inspect in-memory snapshots; even a missing catalog needs an explicit tap.
    val catalogs = remember(guests.keys, snapshots, query, filter, sort) {
        mutableStateOf<Map<String, List<GuestPackage>>?>(null)
    }
    LaunchedEffect(catalogs) {
        if (query.isNotBlank()) delay(120)
        catalogs.value = withContext(Dispatchers.Default) {
            buildMap {
                for (id in guests.keys) {
                    ensureActive()
                    val snapshot = snapshots[id] ?: continue
                    put(id, PackageSearch.results(snapshot.packages, query, filter, sort))
                }
            }
        }
    }
    val pages = remember(target, query, filter, sort) { mutableStateMapOf<String, Int>() }
    val matchingRows = catalogs.value.orEmpty()
    val defaultLimit = if (guests.size == 1) 100 else 20
    val sections = guests.keys.associateWith { id ->
        PackageCatalogRows(id in snapshots, matchingRows[id]?.size, pages[id] ?: defaultLimit)
    }
    val hasCatalog = guests.keys.any { it in snapshots }
    val activePackage = progress.entries.firstOrNull { (id, stage) ->
        id in guests && (batch || stage.startsWith("Packages: ") || stage == "Reading package metadata…" ||
            stage == "Provisioning packages…")
    }
    val controls: @Composable () -> Unit = {
        if (ready.size > 1 || target != null && guests.isEmpty()) {
            val choices = listOf(null to stringResource(R.string.routes_all_integrated)) + ready.map { it.id to it.name }
            SettingsGroup { ChoiceRow(stringResource(R.string.routes_integrated_linux), R.drawable.ic_environments,
                choices, target, ::choose) }
        }
        if (guests.isEmpty()) {
            Text(stringResource(R.string.package_target_unavailable), color = MaterialTheme.colorScheme.error)
            TextButton({ choose(null) }) { Text(stringResource(R.string.routes_all_integrated)) }
        } else {
            if (hasCatalog || query.isNotEmpty()) PackageSearchBar(query, filter, sort, compact,
                search = { query = it.packageQuery(); list.requestScrollToItem(0) },
                filterBy = { filter = it; list.requestScrollToItem(0) },
                orderBy = { sort = it; list.requestScrollToItem(0) }, toggleDensity = { compact = !compact })
            if (guests.size > 1) TextButton({ submit(PackagePlan.allUpdates(guests.keys)) },
                enabled = !busy && guests.keys.none { it in owners }) { Text(stringResource(R.string.package_batch_upgrade)) }
            if (busy && activePackage == null) SettingsHint(stringResource(R.string.operation_busy))
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        val wide = ready.isNotEmpty() && maxWidth >= 820.dp && LocalDensity.current.fontScale <= 1.3f &&
            (ready.size > 1 || hasCatalog || query.isNotBlank())
        val recoveryIndex = recoveryCatalog?.let { packageCatalogHeaderIndex(sections, it, showScopeRow = !wide) }
        if (recoveryCatalog != null) LaunchedEffect(recoveryCatalog, recoveryIndex) {
            if (current() && recoveryIndex != null) list.requestScrollToItem(recoveryIndex)
            recoveryCatalog = null
        }
        val margin = if (maxWidth < 360.dp) 10.dp else 16.dp
        val spacing = Arrangement.spacedBy(8.dp)
        Row(Modifier.widthIn(max = if (wide) 1100.dp else 760.dp).fillMaxSize().padding(horizontal = margin),
            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            if (wide) Column(Modifier.width(310.dp).verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                verticalArrangement = spacing) { controls() }
            Column(Modifier.weight(1f)) {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, verticalArrangement = spacing,
                    contentPadding = PaddingValues(top = 12.dp, bottom = 16.dp)) {
                    if (ready.isEmpty()) item {
                        PackageStart(supported, environments.size, busy, { installing = true }, environmentsPage, vm)
                    } else if (!wide) item(key = "scope") {
                        Column(verticalArrangement = spacing) { controls() }
                    }
                    for ((id, guest) in guests) {
                        val snapshot = snapshots[id]
                        val matching = matchingRows[id]
                        val rows = sections.getValue(id)
                        val count = owners[id] ?: 0
                        val canManage = count == 0 && !busy
                        val needsRead = snapshot != null && shelf.needsRead(generation, id, snapshot)
                        item(key = "guest|$id") {
                            PackageCatalogHeader(guest, count, sessions.count { it.environmentId == id && it.archived },
                                snapshot?.readAt, snapshot?.refreshedAt, matching?.size, busy, filter == "Updates", needsRead) {
                                action(guest, it)
                            }
                            PackageActivity(manager, id, id in progress)
                            // The other scope owns its own checks. Offer it explicitly without copying them.
                            val other = shelf.selection(generation, if (target == null) id else null)
                            if (other.keys.any { it.substringBefore('|') == id }) {
                                val label = if (target == null) guest.name else stringResource(R.string.routes_all_integrated)
                                TextButton({ choose(if (target == null) id else null) }) {
                                    Text(stringResource(R.string.pkg_shelf_switch, label, other.size))
                                }
                            }
                        }
                        when {
                            !rows.hasSnapshot -> continue
                            matching == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                            matching.isEmpty() -> item {
                                SettingsHint(stringResource(when {
                                    query.isNotBlank() -> R.string.package_empty
                                    filter == "Updates" -> R.string.pkg_no_updates
                                    else -> R.string.package_filter_empty
                                }))
                                if (query.isNotBlank() || filter != "All") TextButton({
                                    query = ""; filter = "All"; list.requestScrollToItem(0)
                                }) { Text(stringResource(R.string.pkg_clear_filters)) }
                            }
                            else -> {
                                items(count = rows.visibleCount, key = { guest.packageKey(matching[it]) },
                                    contentType = { "package" }) { index ->
                                    val row = matching[index]
                                    val key = guest.packageKey(row)
                                    val apt = guest.distribution != "alpine"
                                    val getDetails = count == 0 && apt && row.candidateInstalledBytes == null
                                    val direct = count == 0 && !needsRead && (row.installed == null || apt && row.updateAvailable)
                                    Box(Modifier.animateItem()) {
                                        PackageCard(row, key in selection, compact, detail == key, canManage,
                                            select = { checked ->
                                                when {
                                                    !current() -> Unit
                                                    !checked -> deselect(key)
                                                    manager.packages.value[id] !== snapshot -> error = changed
                                                    selection.size >= MAX_PACKAGE_SELECTION -> error = limitMessage
                                                    !shelf.add(generation, target, guest, row) -> error = changed
                                                }
                                            },
                                            expand = { detail = if (detail == key) null else key },
                                            loadDetails = if (!getDetails) null else ({
                                                attempt { manager.packageAction(id, service.sessions, "Details", listOf(key.substringAfter('|'))) }
                                            }),
                                            review = if (!direct) null else ({
                                                val plans = PackagePlan.options(listOf(key), mapOf(key to row), guests)
                                                plans.firstOrNull { it.intent != PackageIntent.Remove }?.let {
                                                    if (manager.packages.value[id] === snapshot &&
                                                        !shelf.needsRead(generation, id, snapshot))
                                                        submit(it, checks = mapOf(key to PackageCheck(guest, row)))
                                                    else error = changed
                                                }
                                            }))
                                    }
                                }
                                if (rows.hasMore) item(key = "more|$id") {
                                    FilledTonalButton({ pages[id] = rows.visibleCount + 100 }, Modifier.fillMaxWidth()) {
                                        Text(stringResource(R.string.package_more, matching.size - rows.visibleCount))
                                    }
                                }
                            }
                        }
                    }
                }
                if (preview == null && recovery != null) {
                    val step = when {
                        lockedRecovery != null -> PackageRecoveryStep.Sessions
                        recoveryRead != null -> PackageRecoveryStep.Read
                        rechecked == true -> PackageRecoveryStep.Review
                        else -> PackageRecoveryStep.Checking
                    }
                    val affected = (lockedRecovery ?: recoveryRead)?.let(guests::get)
                    PackageRecoveryCard(
                        step, affected?.let { bookGuestLabel(it, environments) }, busy,
                        dismiss = { shelf.clearRecovery(generation, recovery) },
                    ) {
                        if (!recoveryIsCurrent(recovery)) return@PackageRecoveryCard
                        val liveSnapshots = manager.packages.value
                        when (step) {
                            PackageRecoveryStep.Sessions -> lockedRecovery?.let { id ->
                                if (service.sessions.sessions.value.any { it.environmentId == id }) ownersFor(id)
                            }
                            PackageRecoveryStep.Read -> {
                                val id = recoveryRead ?: return@PackageRecoveryCard
                                if (recovery.needsRead(id, liveSnapshots[id],
                                        shelf.needsRead(generation, id, liveSnapshots[id])) &&
                                    service.sessions.sessions.value.none { it.environmentId == id } &&
                                    !manager.packageBatchRunning.value && manager.progress.value.isEmpty()) {
                                    attempt { manager.packageAction(id, service.sessions, "Read") }
                                }
                            }
                            PackageRecoveryStep.Review -> {
                                val checkedSnapshots = recoveryGroups.all { id ->
                                    liveSnapshots[id] === snapshots[id] && !recovery.needsRead(id, liveSnapshots[id],
                                        shelf.needsRead(generation, id, liveSnapshots[id]))
                                }
                                if (rechecked == true && checkedSnapshots &&
                                    submit(recovery.source.plan.freshReview(), checks = recovery.source.checks)) {
                                    shelf.clearRecovery(generation, recovery)
                                }
                            }
                            PackageRecoveryStep.Checking -> Unit
                        }
                    }
                }
                if (activePackage != null) {
                    val id = activePackage.key
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(guests[id]?.name.orEmpty() + " · " + operationLabel(activePackage.value),
                            Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall)
                        TextButton({ manager.cancel(id) }) { Text(stringResource(R.string.cancel_label)) }
                    }
                } else if (selection.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 4.dp)) {
                        IconButton({ if (current()) shelf.clear(generation, target) }) {
                            Icon(painterResource(R.drawable.ic_close), stringResource(R.string.clear_selection))
                        }
                        FilledTonalButton({ basket = true }, Modifier.weight(1f)) {
                            Text(stringResource(R.string.pkg_selection, selection.size))
                        }
                    }
                }
            }
        }
    }
    if (installing) InstallEnvironmentDialog("Debian ${environments.size + 1}", { installing = false }) { name, distribution ->
        manager.create(name, distribution)
    }
    if (basket && selection.isNotEmpty()) {
        val needsRead = guests.keys.filterTo(mutableSetOf()) { shelf.needsRead(generation, it, snapshots[it]) }
        PackageBasket(selection, guests, snapshots, owners, busy, needsRead, dismiss = { basket = false },
            remove = ::deselect, manageSessions = ::ownersFor,
            read = { id ->
                basket = false
                guests[id]?.let { action(it, PackageCatalogAction.Read) }
            },
            review = { plan ->
                if (shelf.canReview(generation, target, selection, plan, snapshots, manager.packages.value)) {
                    val checks = selection.filterKeys { key ->
                        plan.groups[key.substringBefore('|')]?.contains(key.substringAfter('|')) == true
                    }
                    submit(plan, checks = checks)
                } else error = changed
            }, failure = { error = it })
    }
    editing?.let { id ->
        val guest = guests[id]
        if (guest != null) PackageNamesDialog(guest, profile, !busy && id !in owners, dismiss = { editing = null },
            review = { submit(it) }, provision = { names ->
                if (attempt { manager.retryProvision(id, service.sessions, names) }) editing = null
            })
        else if (manager.isLoaded) LaunchedEffect(id) { editing = null }
    }
    repair?.let { guest ->
        val unavailable = stringResource(R.string.package_target_unavailable)
        Prompt(stringResource(R.string.package_repair), label = "",
            message = stringResource(R.string.package_repair_warning, guest.name),
            confirm = stringResource(R.string.continue_label), dismiss = { repair = null }) {
            check(guests[guest.id] == guest) { unavailable }
            manager.packageAction(guest.id, service.sessions, "Repair")
        }
    }
    refreshGuest?.let { guest ->
        val title = stringResource(R.string.pkg_download)
        val unavailable = stringResource(R.string.package_target_unavailable)
        val locked = stringResource(R.string.package_close_sessions)
        val working = stringResource(R.string.operation_busy)
        Prompt(title, label = "", message = stringResource(R.string.pkg_panel_refresh_confirm,
            bookGuestLabel(guest, environments)), confirm = title, dismiss = { refreshGuest = null }) {
            check(current() && refreshGuest == guest &&
                manager.environments.value.any { it == guest && it.ready }) { unavailable }
            check(service.sessions.sessions.value.none { it.environmentId == guest.id }) { locked }
            check(!manager.packageBatchRunning.value && manager.progress.value.isEmpty()) { working }
            manager.packageAction(guest.id, service.sessions, "Refresh")
        }
    }
    preview?.let { plan ->
        PackageReviewDialog(manager, plan, guests, owners.keys, busy, dismiss = { preview = null },
            apply = { submit(plan, apply = true) },
            reviewSessions = { id, retainPreview ->
                val source = previewSource
                if (current() && preview === plan && source != null && source.plan === plan && id in plan.groups) {
                    val live = manager.environments.value.filter { it.ready }.associateBy { it.id }
                    val occupied = service.sessions.sessions.value.mapNotNull { it.environmentId }.toSet()
                    // Include the rendered blocker if its last session finished just before the tap.
                    val blocked = (occupied + id).intersect(plan.groups.keys)
                    if (!retainPreview || shelf.rememberRecovery(generation, target, source, live, blocked,
                            manager.packages.value)) {
                        preview = null
                        if (id in occupied) ownersFor(id)
                    } else {
                        preview = null
                        error = changed
                    }
                }
            },
            returnToSelection = if (selection.isNotEmpty()) ({
                if (current() && preview === plan) {
                    preview = null
                    basket = shelf.selection(generation, target).isNotEmpty()
                }
            }) else null,
            returnToCatalog = { id ->
                if (current() && preview === plan && id in plan.groups && id in guests) {
                    preview = null
                    // Keep the query, filter and checks in their original scope.
                    // Focus that guest without changing scope or refreshing any indexes.
                    recoveryCatalog = id
                }
            },
            returnToTask = returnToTask?.takeIf { target == initialTarget && plan.installsGitFor(target) }?.let { open ->
                {
                    if (current() && preview === plan && plan.installsGitFor(target) &&
                        manager.environments.value.any { it.id == target && it.ready }) {
                        preview = null
                        open()
                    }
                }
            }, returnToTaskLabel = returnToTaskLabel,
            reviewRefresh = { id ->
                val guest = guests[id]
                if (current() && preview === plan && plan.intent != PackageIntent.Remove && id in plan.groups &&
                    guest != null && manager.environments.value.any { it == guest && it.ready } &&
                    service.sessions.sessions.value.none { it.environmentId == id } &&
                    !manager.packageBatchRunning.value && manager.progress.value.isEmpty()) {
                    preview = null
                    refreshGuest = guest
                    recoveryCatalog = id
                }
            })
    }
    error?.let { message ->
        AlertDialog(onDismissRequest = { error = null }, text = { Text(operationLabel(message)) },
            confirmButton = { TextButton({ error = null }) { Text(stringResource(R.string.close_label)) } })
    }
}

private fun String.packageQuery() = take(256).map { if (it.isISOControl()) ' ' else it }.joinToString("")

@Composable
private fun PackageActivity(manager: EnvironmentManager, id: String, working: Boolean) {
    val outcomes by manager.packageResults.collectAsStateWithLifecycle()
    val outputs by manager.packageOutput.collectAsStateWithLifecycle()
    val output = outputs[id]
    var expanded by rememberSaveable(id) { mutableStateOf(false) }
    val receipt = outcomes[id].takeUnless { working }
    val result = receipt?.outcome
    val exit = packageExitCode(result)
    val missing = packageMissingDiagnostic(result, output)
    Column {
        if (result != null) {
            Text(when {
                missing -> stringResource(R.string.pkg_panel_missing_unknown)
                exit != null -> stringResource(R.string.pkg_panel_apply_failed)
                else -> operationLabel(result)
            }, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall,
                color = if (result == "Complete") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            if (missing) SettingsHint(stringResource(R.string.pkg_panel_missing_hint))
            if (receipt?.interruptedWrite == true) SettingsHint(stringResource(R.string.pkg_panel_interrupted_write))
        }
        if (!output.isNullOrBlank() || exit != null) {
            TextButton({ expanded = !expanded }) {
                Icon(painterResource(if (expanded) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down), null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(if (exit != null) R.string.pkg_panel_details else R.string.package_output))
            }
            if (expanded) {
                if (exit != null) SettingsHint(stringResource(R.string.boundary_package_exit, ltr(exit)))
                if (output != null) PackageOutput(output)
                if (exit != null) SettingsHint(stringResource(R.string.pkg_panel_recovery_details))
            }
        }
    }
}

@Composable
private fun PackageStart(
    supported: Boolean, instances: Int, busy: Boolean, install: () -> Unit, environments: () -> Unit, vm: () -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!supported) {
            DistroStart(false, vm)
            SettingsHint(stringResource(R.string.routes_vm_package_choice))
        } else {
            FeatureEmptyState(R.drawable.ic_list,
                stringResource(if (instances == 0) R.string.routes_package_empty else R.string.routes_package_empty_pending),
                stringResource(if (instances == 0) R.string.routes_package_empty_hint else R.string.routes_package_pending_hint))
            if (instances < 20) Button(install, Modifier.fillMaxWidth(), enabled = !busy) {
                Icon(painterResource(R.drawable.ic_add), null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.install_linux))
            }
            if (busy) SettingsHint(stringResource(R.string.operations_busy_hint))
        }
        if (instances > 0 || !supported) TextButton(environments, Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.manage_environments))
        }
        if (supported) SettingsGroup {
            NavigationRow(R.drawable.ic_guest_vm, stringResource(R.string.routes_optional_vm),
                stringResource(R.string.routes_vm_intro), vm)
        }
    }
}
