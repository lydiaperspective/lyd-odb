package com.lyd.odb

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

private enum class Naming { NEW_PROFILE, COPY_PROFILE, RENAME_PROFILE, NEW_PAGE, RENAME_PAGE }
private data class NameRequest(val action: Naming, val profileId: String, val pageId: String? = null, val initial: String = "")
private data class DeleteRequest(val profileId: String, val pageId: String? = null, val name: String)

@Composable
internal fun Dashboard(s: ObdSettings, state: ConnectionState, available: List<Signal>, store: SettingsStore,
                       startLog: () -> Unit, stopLog: () -> Unit) {
    val layouts = s.dashboards
    val profile = layouts.active
    var manageProfiles by remember { mutableStateOf(false) }
    var nameRequest by remember { mutableStateOf<NameRequest?>(null) }
    var deleteRequest by remember { mutableStateOf<DeleteRequest?>(null) }
    var newPageId by remember { mutableStateOf<String?>(null) }
    val updatePage: (String, String, (DashboardPage) -> DashboardPage) -> Unit = { pid, sid, edit ->
        store.updateDashboards { it.updatePage(pid, sid, edit) }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Dashboard", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = { manageProfiles = true }) { Text("Profiles") }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (state.logging) Button(onClick = stopLog) { Text("Stop recording") }
            else Button(onClick = startLog, enabled = state.phase == Phase.CONNECTED && !state.diagnosticBusy) { Text("Start recording") }
            Text(profile.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
        if (state.logging) Text("${state.samples} samples recorded", color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.bodySmall)
        key(profile.id) {
            ProfilePages(profile, state, available, newPageId, onPageSelected = { newPageId = null },
                renamePage = { page -> nameRequest = NameRequest(Naming.RENAME_PAGE, profile.id, page.id, page.name) },
                addPage = { nameRequest = NameRequest(Naming.NEW_PAGE, profile.id, initial = "Screen ${profile.pages.size + 1}") },
                deletePage = { page -> deleteRequest = DeleteRequest(profile.id, page.id, page.name) },
                updatePage = { page, edit -> updatePage(profile.id, page, edit) })
        }
    }
    if (manageProfiles) AlertDialog(
        onDismissRequest = { manageProfiles = false },
        title = { Text("Dashboard profiles") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Layouts are saved automatically. Select a profile to load all its screens.", style = MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items(layouts.profiles, key = { it.id }) { p ->
                        Row(Modifier.fillMaxWidth().clickable {
                            store.updateDashboards { it.select(p.id) }
                        }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = p.id == profile.id, onClick = { store.updateDashboards { it.select(p.id) } })
                            Column(Modifier.weight(1f)) {
                                Text(p.name, fontWeight = FontWeight.SemiBold)
                                Text("${p.pages.size} screen(s) • ${p.pages.sumOf { it.gauges.size }} displays", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                OutlinedButton(onClick = {
                    manageProfiles = false
                    nameRequest = NameRequest(Naming.NEW_PROFILE, profile.id)
                }, modifier = Modifier.fillMaxWidth()) { Text("+ New empty profile") }
                OutlinedButton(onClick = {
                    manageProfiles = false
                    nameRequest = NameRequest(Naming.COPY_PROFILE, profile.id, initial = "${profile.name} copy")
                }, modifier = Modifier.fillMaxWidth()) { Text("Duplicate current profile") }
                Row {
                    TextButton(onClick = {
                        manageProfiles = false
                        nameRequest = NameRequest(Naming.RENAME_PROFILE, profile.id, initial = profile.name)
                    }, modifier = Modifier.weight(1f)) { Text("Rename") }
                    TextButton(enabled = layouts.profiles.size > 1, onClick = {
                        manageProfiles = false
                        deleteRequest = DeleteRequest(profile.id, name = profile.name)
                    }, modifier = Modifier.weight(1f)) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { manageProfiles = false }) { Text("Done") } }
    )
    nameRequest?.let { request ->
        val title = when (request.action) {
            Naming.NEW_PROFILE -> "New profile"
            Naming.COPY_PROFILE -> "Duplicate profile"
            Naming.RENAME_PROFILE -> "Rename profile"
            Naming.NEW_PAGE -> "Add dashboard screen"
            Naming.RENAME_PAGE -> "Rename screen"
        }
        val names = if (request.action in listOf(Naming.NEW_PAGE, Naming.RENAME_PAGE))
            layouts.profiles.firstOrNull { it.id == request.profileId }?.pages.orEmpty().filterNot { it.id == request.pageId }.map { it.name }
        else layouts.profiles.filterNot { request.action == Naming.RENAME_PROFILE && it.id == request.profileId }.map { it.name }
        NameDialog(title, request.initial, names, { nameRequest = null }) { name ->
            when (request.action) {
                Naming.NEW_PROFILE -> store.updateDashboards { it.add(DashboardProfile(name = name, pages = listOf(DashboardPage(name = "Main")))) }
                Naming.COPY_PROFILE -> store.updateDashboards { l -> l.profiles.firstOrNull { it.id == request.profileId }?.let { l.add(it.copyAs(name)) } ?: l }
                Naming.RENAME_PROFILE -> store.updateDashboards { l -> l.updateProfile(request.profileId) { it.copy(name = name) } }
                Naming.NEW_PAGE -> {
                    val page = DashboardPage(name = name)
                    store.updateDashboards { l -> l.updateProfile(request.profileId) { it.copy(pages = it.pages + page) } }
                    newPageId = page.id
                }
                Naming.RENAME_PAGE -> request.pageId?.let { updatePage(request.profileId, it) { p -> p.copy(name = name) } }
            }
            nameRequest = null
        }
    }
    deleteRequest?.let { request ->
        AlertDialog(onDismissRequest = { deleteRequest = null },
            title = { Text("Delete ${if (request.pageId == null) "profile" else "screen"}?") },
            text = { Text("“${request.name}” and its displays will be removed. Recorded data and other layouts are unaffected.") },
            confirmButton = { TextButton(onClick = {
                store.updateDashboards { layouts ->
                    if (request.pageId == null) layouts.delete(request.profileId) else layouts.removePage(request.profileId, request.pageId)
                }
                deleteRequest = null
            }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleteRequest = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ProfilePages(profile: DashboardProfile, state: ConnectionState, available: List<Signal>,
                         newPageId: String?, onPageSelected: () -> Unit,
                         renamePage: (DashboardPage) -> Unit, addPage: () -> Unit, deletePage: (DashboardPage) -> Unit,
                         updatePage: (String, (DashboardPage) -> DashboardPage) -> Unit) {
    val pager = rememberPagerState { profile.pages.size }
    val scope = rememberCoroutineScope()
    val current = profile.pages[pager.currentPage.coerceIn(profile.pages.indices)]
    var editing by rememberSaveable { mutableStateOf(false) }
    var screenMenu by remember { mutableStateOf(false) }
    var editingGauge by remember { mutableStateOf<Gauge?>(null) }
    var dialogPage by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(newPageId, profile.pages.size) {
        if (newPageId != null) {
            val index = profile.pages.indexOfFirst { it.id == newPageId }
            if (index >= 0) { pager.scrollToPage(index); onPageSelected() }
        } else if (pager.currentPage >= profile.pages.size) pager.scrollToPage(profile.pages.lastIndex)
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { scope.launch { pager.animateScrollToPage((pager.currentPage - 1).coerceAtLeast(0)) } },
                enabled = pager.currentPage > 0, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("‹") }
            Column(Modifier.weight(1f)) {
                Text(current.name, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("Screen ${pager.currentPage.coerceIn(profile.pages.indices) + 1} of ${profile.pages.size} • Swipe", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = { scope.launch { pager.animateScrollToPage((pager.currentPage + 1).coerceAtMost(profile.pages.lastIndex)) } },
                enabled = pager.currentPage < profile.pages.lastIndex, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("›") }
            Box {
                TextButton(onClick = { screenMenu = true }) { Text("Screens") }
                DropdownMenu(expanded = screenMenu, onDismissRequest = { screenMenu = false }) {
                    profile.pages.forEachIndexed { i, page ->
                        DropdownMenuItem(text = { Text(page.name) }, onClick = { screenMenu = false; scope.launch { pager.animateScrollToPage(i) } })
                    }
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text("+ Add screen") }, onClick = { screenMenu = false; addPage() })
                    DropdownMenuItem(text = { Text("Rename screen") }, onClick = { screenMenu = false; renamePage(current) })
                    DropdownMenuItem(text = { Text("Delete screen") }, enabled = profile.pages.size > 1, onClick = { screenMenu = false; deletePage(current) })
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { editingGauge = null; dialogPage = current.id }) { Text("+ Add display") }
            TextButton(onClick = { editing = !editing }) { Text(if (editing) "Done" else "Edit layout") }
        }
        HorizontalPager(state = pager, modifier = Modifier.weight(1f).fillMaxWidth(), key = { profile.pages[it].id }) { index ->
            val page = profile.pages[index]
            LazyVerticalGrid(columns = GridCells.Adaptive(155.dp), modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(top = 5.dp, bottom = 16.dp)) {
                if (page.gauges.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                    Text("No displays yet. Add a number or dial to this screen.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
                }
                items(page.gauges, key = { it.id }) { gauge ->
                    val position = page.gauges.indexOf(gauge)
                    GaugeCard(gauge, state.readings[gauge.signal], state, editing,
                        onEdit = { editingGauge = gauge; dialogPage = page.id },
                        onRemove = { updatePage(page.id) { it.copy(gauges = it.gauges.filterNot { g -> g.id == gauge.id }) } },
                        onMove = { delta -> updatePage(page.id) { p ->
                            val list = p.gauges.toMutableList()
                            val start = list.indexOfFirst { it.id == gauge.id }
                            val end = start + delta
                            if (start in list.indices && end in list.indices) list.add(end, list.removeAt(start))
                            p.copy(gauges = list)
                        } }, canUp = position > 0, canDown = position < page.gauges.lastIndex)
                }
            }
        }
    }
    dialogPage?.let { pageId ->
        GaugeDialog(editingGauge, available, state.phase, onDismiss = { dialogPage = null; editingGauge = null }) { gauge ->
            updatePage(pageId) { p ->
                p.copy(gauges = if (editingGauge == null) p.gauges + gauge else p.gauges.map { if (it.id == gauge.id) gauge else it })
            }
            dialogPage = null; editingGauge = null
        }
    }
}

@Composable
private fun NameDialog(title: String, initial: String, names: List<String>, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var value by remember { mutableStateOf(initial.take(40)) }
    val name = value.trim()
    val duplicate = names.any { it.equals(name, ignoreCase = true) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = {
        OutlinedTextField(value = value, onValueChange = { value = it.take(40) }, label = { Text("Name") },
            isError = duplicate, singleLine = true, supportingText = { if (duplicate) Text("Name already exists") })
    }, confirmButton = { Button(onClick = { onSave(name) }, enabled = name.isNotEmpty() && !duplicate) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
private fun GaugeDialog(existing: Gauge?, available: List<Signal>, phase: Phase, onDismiss: () -> Unit, onSave: (Gauge) -> Unit) {
    var signal by remember(existing, available) { mutableStateOf(if (existing == null) available.firstOrNull() else existing.signal.takeIf { it in available }) }
    var type by remember(existing) { mutableStateOf(existing?.type ?: DisplayType.NUMBER) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (existing == null) "Add display" else "Edit display") }, text = {
        Column(Modifier.heightIn(max = 410.dp)) {
            if (available.isEmpty()) {
                Text("No verified data sources. Connect to the vehicle, then run Settings → Adapter capabilities → Test capabilities. Only verified sources can be added.")
            } else {
                if (phase == Phase.DISCONNECTED) Text("Sources from the last saved capability report.", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DisplayType.entries.forEach { item ->
                        FilterChip(selected = type == item, onClick = { type = item }, label = { Text(if (item == DisplayType.DIAL) "Dial" else "Number") })
                    }
                }
                Text("Data source", fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 8.dp))
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    available.forEach { item ->
                        Row(Modifier.fillMaxWidth().clickable { signal = item }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = signal == item, onClick = { signal = item })
                            Column(Modifier.weight(1f)) {
                                Text(item.title)
                                Text(item.unit, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }, confirmButton = { Button(onClick = {
        signal?.takeIf { it in available }?.let { onSave(existing?.copy(signal = it, type = type) ?: Gauge(signal = it, type = type)) }
    }, enabled = signal?.let { it in available } == true) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}
