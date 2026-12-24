package com.lyd.odb

import androidx.compose.foundation.clickable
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

@Composable
internal fun VehiclePanel(controller: ObdController, phase: Phase, message: (String) -> Unit) {
    val registry by controller.vehicles.state.collectAsState()
    val busy by controller.backupBusy.collectAsState()
    val active = registry.active
    var choose by rememberSaveable { mutableStateOf(false) }
    var edit by remember { mutableStateOf<VehicleProfile?>(null) }
    val canSwitch = phase == Phase.DISCONNECTED && !busy
    Text(active.name, fontWeight = FontWeight.SemiBold)
    if (active.details.isNotBlank()) Text(active.details, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text("Each vehicle has separate dashboards, settings, diagnostics, warnings, logs and maintenance history.", style = MaterialTheme.typography.bodySmall)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick = { choose = true }, enabled = !busy, modifier = Modifier.weight(1f)) { Text("Switch") }
        OutlinedButton(onClick = { edit = VehicleProfile(name = "") }, enabled = canSwitch && registry.profiles.size < 100, modifier = Modifier.weight(1f)) { Text("+ Add") }
        TextButton(onClick = { edit = active }, enabled = !busy) { Text("Edit") }
    }
    if (!canSwitch) Text("Disconnect before switching or adding vehicles.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (choose) VehicleProfilePicker(controller, phase, message) { choose = false }
    edit?.let { VehicleProfileEditor(controller, phase, it, message, onDismiss = { edit = null }, onSaved = { edit = null }) }
}

/** Shared by the persistent main header and the Settings vehicle panel. */
@Composable
internal fun VehicleProfilePicker(controller: ObdController, phase: Phase, message: (String) -> Unit, onDismiss: () -> Unit) {
    val registry by controller.vehicles.state.collectAsState()
    val busy by controller.backupBusy.collectAsState()
    val active = registry.active
    val canSwitch = phase == Phase.DISCONNECTED && !busy
    var edit by remember { mutableStateOf<VehicleProfile?>(null) }
    val editing = edit
    if (editing != null) {
        VehicleProfileEditor(controller, phase, editing, message, onDismiss = { edit = null }, onSaved = {
            edit = null
            onDismiss()
        })
    } else AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Vehicle profiles") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!canSwitch) Text(
                    if (busy) "Wait for the backup operation to finish." else "Disconnect before switching or adding vehicles. Your current session will not be interrupted.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall
                )
                LazyColumn(Modifier.heightIn(max = 330.dp)) {
                    items(registry.profiles, key = { it.id }) { p ->
                        val selected = p.id == active.id
                        val enabled = !busy && (selected || canSwitch)
                        val select = {
                            if (selected) onDismiss()
                            else {
                                val failure = controller.selectVehicle(p.id)
                                if (failure == null) onDismiss() else message(failure)
                            }
                        }
                        Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = select).padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = selected, onClick = select, enabled = enabled)
                            Column(Modifier.weight(1f)) {
                                Text(p.name, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                    color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                                if (p.details.isNotBlank()) Text(p.details, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                HorizontalDivider()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { edit = VehicleProfile(name = "") },
                        enabled = canSwitch && registry.profiles.size < 100, modifier = Modifier.weight(1f)) { Text("+ Add vehicle") }
                    TextButton(onClick = { edit = active }, enabled = !busy, modifier = Modifier.weight(1f)) { Text("Edit active") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
private fun VehicleProfileEditor(controller: ObdController, phase: Phase, profile: VehicleProfile, message: (String) -> Unit,
                                 onDismiss: () -> Unit, onSaved: () -> Unit) {
    val registry by controller.vehicles.state.collectAsState()
    val busy by controller.backupBusy.collectAsState()
    var name by remember(profile.id) { mutableStateOf(profile.name) }
    var details by remember(profile.id) { mutableStateOf(profile.details) }
    val existing = registry.profiles.any { it.id == profile.id }
    val duplicate = registry.profiles.any { it.id != profile.id && it.name.equals(name.trim(), ignoreCase = true) }
    val canSwitch = phase == Phase.DISCONNECTED && !busy
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (existing) "Edit vehicle" else "New vehicle") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it.take(100) }, label = { Text("Vehicle name") }, singleLine = true, isError = duplicate,
                supportingText = { if (duplicate) Text("Name already exists") })
            OutlinedTextField(details, { details = it.take(500) }, label = { Text("Year, engine, trim, notes") }, minLines = 2)
            if (!existing) Text("The new vehicle starts with a separate default dashboard and empty history.", style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = { Button(enabled = !busy && name.isNotBlank() && !duplicate && (existing || canSwitch), onClick = {
        val updated = profile.copy(name = name.trim(), details = details.trim())
        val failure = if (existing) controller.editVehicle(updated) else controller.addVehicle(updated)
        if (failure != null) message(failure) else onSaved()
    }) { Text("Save") } }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}
