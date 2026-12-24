package com.lyd.odb

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import kotlinx.coroutines.launch
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun DiagnosticsScreen(
    state: ConnectionState,
    scans: List<DiagnosticScan>,
    scanNow: () -> Unit,
    clearCodes: () -> Unit,
    export: (DiagnosticScan) -> Unit,
    exportAll: () -> Unit,
    delete: (String) -> Unit,
    addMaintenance: (DiagnosticScan, FaultCategory, Fault) -> Unit
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val accent = MaterialTheme.colorScheme.primary
    val amber = MaterialTheme.colorScheme.secondary
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmedParked by remember { mutableStateOf(false) }
    var deleteId by remember { mutableStateOf<String?>(null) }
    val formatter = remember { DateTimeFormatter.ofPattern("MMM d, yyyy • HH:mm:ss").withZone(ZoneId.systemDefault()) }
    val historyListState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val openScan: (String) -> Unit = { id -> selectedId = id; scope.launch { historyListState.animateScrollToItem(2) } }
    val selected = scans.firstOrNull { it.id == selectedId } ?: scans.firstOrNull()
    val canScan = state.phase == Phase.CONNECTED && !state.diagnosticBusy
    val canClear = canScan && !state.logging

    LazyColumn(Modifier.fillMaxSize(), state = historyListState, verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Text("Diagnostics", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text("Standard OBD-II trouble codes", color = muted, style = MaterialTheme.typography.bodySmall)
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { selectedId = null; scanNow() }, enabled = canScan, modifier = Modifier.weight(1f)) { Text("Scan codes") }
                OutlinedButton(onClick = { confirmedParked = false; confirmClear = true }, enabled = canClear,
                    modifier = Modifier.weight(1f), colors = ButtonDefaults.outlinedButtonColors(contentColor = amber)) { Text("Clear codes") }
            }
            if (state.diagnosticBusy) {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
            }
            state.diagnosticMessage?.let { Text(it, color = if (state.diagnosticBusy) muted else accent, modifier = Modifier.padding(top = 5.dp),
                style = MaterialTheme.typography.bodySmall) }
            if (state.logging) Text("Stop the drive recording before clearing codes.", color = muted, style = MaterialTheme.typography.bodySmall)
            if (state.phase != Phase.CONNECTED) Text("Connect to scan. Previous results remain available offline.", color = muted, style = MaterialTheme.typography.bodySmall)
        }
        if (selected == null) {
            item {
                DiagnosticPanel("No scan history") {
                    Text("Connect to the vehicle and scan for stored, pending and permanent codes. Results are saved here.", color = muted)
                }
            }
        } else {
            item {
                DiagnosticPanel(if (selected.id == scans.firstOrNull()?.id) "Latest saved scan" else "Historical scan") {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${selected.uniqueCodes} unique codes", style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold, color = if (selected.uniqueCodes > 0) amber else accent)
                            Text(formatter.format(selected.time), color = muted, style = MaterialTheme.typography.bodySmall)
                        }
                        if (selected.id != scans.firstOrNull()?.id) TextButton(onClick = { selectedId = null }) { Text("Latest") }
                    }
                    Text(selected.reason.label, color = muted)
                    Text(when (selected.milOn) {
                        true -> "Check engine light: ON (reported)"
                        false -> "Check engine light: OFF (reported)"
                        null -> "Check engine light: unknown"
                    }, color = if (selected.milOn == true) amber else muted, fontWeight = FontWeight.SemiBold)
                    selected.reportedCount?.let { Text("ECU-reported stored count: $it", color = muted) }
                    selected.driveLog?.let { Text("Drive: $it", color = muted, style = MaterialTheme.typography.bodySmall) }
                    selected.clearOutcome?.let { Text(it, color = amber, fontWeight = FontWeight.SemiBold) }
                    if (!selected.fullyResponded) Text("Not all requests completed. A missing response is not proof that no faults exist.", color = amber, style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { export(selected) }) { Text("Export scan CSV") }
                }
            }
            items(selected.results, key = { "${selected.id}-${it.category.name}" }) { result ->
                DiagnosticPanel(result.category.label) {
                    Text(when {
                        result.status == FaultStatus.COMPLETE && result.codes.isEmpty() -> "No codes reported"
                        result.status == FaultStatus.COMPLETE -> "${result.codes.size} codes reported"
                        else -> result.status.label
                    }, color = if (result.status == FaultStatus.COMPLETE && result.codes.isEmpty()) accent else amber,
                        fontWeight = FontWeight.SemiBold)
                    result.codes.forEach { fault ->
                        HorizontalDivider(Modifier.padding(vertical = 3.dp))
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(fault.code, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = accent)
                            Spacer(Modifier.weight(1f))
                            fault.ecu?.let { Text("ECU $it", color = muted, style = MaterialTheme.typography.labelSmall) }
                        }
                        Text(FaultDecoder.description(fault.code) ?: "Description not bundled; verify this code for your vehicle.", color = muted)
                        OutlinedButton(onClick = { addMaintenance(selected, result.category, fault) }) { Text("Add to maintenance") }
                    }
                    if (result.category == FaultCategory.PERMANENT) {
                        Text("Permanent codes are removed by the ECU after successful monitor checks, not by the clear button.", color = muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        if (scans.isNotEmpty()) {
            item {
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Scan history (${scans.size})", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    TextButton(onClick = exportAll) { Text("Export all") }
                }
            }
            items(scans, key = { it.id }) { scan ->
                Surface(color = MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.medium) {
                    Row(Modifier.fillMaxWidth().clickable { openScan(scan.id) }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(formatter.format(scan.time), fontWeight = if (scan.id == selected?.id) FontWeight.Bold else FontWeight.Normal)
                            Text("${scan.reason.label} • ${scan.uniqueCodes} codes" + if (!scan.fullyResponded) " • incomplete" else "",
                                style = MaterialTheme.typography.bodySmall, color = muted)
                        }
                        TextButton(onClick = { openScan(scan.id) }) { Text("View") }
                        TextButton(onClick = { deleteId = scan.id }, enabled = !state.diagnosticBusy) { Text("Delete", color = amber) }
                    }
                }
            }
        }
        item {
            Text("Generic emissions-related OBD-II diagnostics only. A code identifies a detected condition, not a confirmed failed part.", color = muted, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (confirmClear) {
        AlertDialog(onDismissRequest = { confirmClear = false },
            title = { Text("Clear vehicle fault codes?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("This can erase stored and pending codes, freeze-frame information, and reset emissions readiness. It does not repair the fault or directly erase permanent codes.")
                    Text("The app saves a pre-clear scan, verifies fresh RPM and speed readings are both zero, and rescans after the request.", color = muted)
                    Row(Modifier.fillMaxWidth().clickable { confirmedParked = !confirmedParked }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = confirmedParked, onCheckedChange = { confirmedParked = it })
                        Text("Vehicle safely parked, parking brake engaged, ignition ON, engine OFF.")
                    }
                }
            },
            confirmButton = {
                Button(onClick = { confirmClear = false; selectedId = null; clearCodes() }, enabled = confirmedParked && canClear,
                    colors = ButtonDefaults.buttonColors(containerColor = amber, contentColor = MaterialTheme.colorScheme.onSecondary)) { Text("Clear codes") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } })
    }
    deleteId?.let { id ->
        AlertDialog(onDismissRequest = { deleteId = null }, title = { Text("Delete scan record?") },
            text = { Text("Only the saved local record will be removed, not vehicle codes.") },
            confirmButton = { TextButton(onClick = { delete(id); if (selectedId == id) selectedId = null; deleteId = null }) { Text("Delete", color = amber) } },
            dismissButton = { TextButton(onClick = { deleteId = null }) { Text("Cancel") } })
    }
}
@Composable
private fun DiagnosticPanel(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            content()
        }
    }
}
