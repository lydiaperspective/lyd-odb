package com.lyd.odb

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val warningTime = DateTimeFormatter.ofPattern("MMM d, HH:mm:ss").withZone(ZoneId.systemDefault())

@Composable
internal fun WarningsScreen(connection: ConnectionState, enabled: Boolean, warnings: WarningState,
                            dismiss: (String) -> Unit, ignore: (WarningRule) -> Unit, unignore: (WarningRule) -> Unit, addMaintenance: (WarningRecord) -> Unit) {
    var showIgnored by rememberSaveable { mutableStateOf(false) }
    var confirmIgnore by remember { mutableStateOf<WarningRule?>(null) }
    val active = if (enabled && connection.phase == Phase.CONNECTED) warnings.active else emptyList()
    val activeIds = active.map { it.id }.toSet()
    val history = warnings.records.filterNot { it.id in activeIds }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Warnings", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = { showIgnored = !showIgnored }) {
                    Text(if (showIgnored) "Back to warnings" else "Ignored (${warnings.ignored.size})")
                }
            }
        }
        if (showIgnored) {
            item { Text("Ignored warning types are not evaluated until restored. This does not disable the vehicle's own warning lights.", style = MaterialTheme.typography.bodySmall) }
            if (warnings.ignored.isEmpty()) item { Text("No ignored warning types.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(warnings.ignored.sortedBy { it.ordinal }, key = { it.name }) { rule ->
                Surface(color = MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.medium) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(rule.title, fontWeight = FontWeight.SemiBold)
                        Text(rule.detail, style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { unignore(rule) }) { Text("Unignore") }
                    }
                }
            }
        } else {
            item {
                Surface(color = MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.medium) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(when {
                            !enabled -> "Monitoring disabled in Settings"
                            connection.phase != Phase.CONNECTED -> "Connect to monitor the vehicle"
                            connection.diagnosticBusy -> "Paused during diagnostic scan"
                            connection.warningLastSample == null -> "Waiting for supported live data"
                            else -> "${connection.warningRulesEvaluated} of ${WarningRule.entries.size - warnings.ignored.size} enabled checks evaluated"
                        }, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                        if (connection.phase == Phase.CONNECTED && enabled) connection.warningLastSample?.let {
                            Text("Last check: ${warningTime.format(it)}", style = MaterialTheme.typography.bodySmall)
                        }
                        Text("Screening estimates, not confirmed faults or predictions. Missing data can prevent checks. Always heed vehicle warning lights and the owner's manual.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            item { Text("Active (${active.size})", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium) }
            if (active.isEmpty()) item { Text("No active app warnings. This does not confirm that the vehicle is fault-free.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(active, key = { it.id }) { warning ->
                WarningCard(warning, true, { dismiss(warning.id) }, { confirmIgnore = warning.rule }, { addMaintenance(warning) })
            }
            item { Text("Warning history", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium) }
            if (history.isEmpty()) item { Text("No past warnings.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(history, key = { it.id }) { warning -> WarningCard(warning, false, {}, { confirmIgnore = warning.rule }, { addMaintenance(warning) }) }
        }
    }
    confirmIgnore?.let { rule ->
        AlertDialog(onDismissRequest = { confirmIgnore = null }, title = { Text("Ignore this warning type?") },
            text = { Text("“${rule.title}” will be suppressed until you restore it in the Ignored menu. The vehicle's own warnings are unaffected.") },
            confirmButton = { TextButton(onClick = { ignore(rule); confirmIgnore = null }) { Text("Ignore type") } },
            dismissButton = { TextButton(onClick = { confirmIgnore = null }) { Text("Cancel") } })
    }
}
@Composable
private fun WarningCard(warning: WarningRecord, active: Boolean, dismiss: () -> Unit, ignore: () -> Unit, addMaintenance: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.large) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(if (active) warning.rule.priority.label else warning.status.label, style = MaterialTheme.typography.labelLarge,
                color = if (active && warning.rule.priority == WarningPriority.HIGH) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary)
            Text(warning.rule.title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            Text(warningTime.format(warning.detectedAt), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            Text(warning.evidence, fontWeight = FontWeight.SemiBold)
            Text(warning.rule.detail, style = MaterialTheme.typography.bodySmall)
            Text(warning.rule.nextStep, style = MaterialTheme.typography.bodySmall)
            warning.driveLog?.let { Text("Recording: $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            OutlinedButton(onClick = addMaintenance) { Text("Add to maintenance") }
            if (active) Row {
                TextButton(onClick = dismiss) { Text("Dismiss") }
                TextButton(onClick = ignore) { Text("Ignore type") }
            }
        }
    }
}
