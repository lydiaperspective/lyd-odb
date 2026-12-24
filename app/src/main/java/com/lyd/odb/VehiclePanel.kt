package com.lyd.odb

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun VehiclePanel(controller: ObdController, phase: Phase, message: (String) -> Unit) {
    val registry by controller.vehicles.state.collectAsState()
    val busy by controller.backupBusy.collectAsState()
    val active = registry.active
    var choose by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf<VehicleProfile?>(null) }
    val canSwitch = phase == Phase.DISCONNECTED && !busy
    Text(active.name, fontWeight = FontWeight.SemiBold)
    if (active.details.isNotBlank()) Text(active.details, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text("Each vehicle has separate dashboards, settings, diagnostics, warnings, logs and maintenance history.", style = MaterialTheme.typography.bodySmall)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick = { choose = true }, enabled = canSwitch, modifier = Modifier.weight(1f)) { Text("Switch") }
        OutlinedButton(onClick = { edit = VehicleProfile(name = "") }, enabled = canSwitch && registry.profiles.size < 100, modifier = Modifier.weight(1f)) { Text("+ Add") }
        TextButton(onClick = { edit = active }, enabled = !busy) { Text("Edit") }
    }
    if (!canSwitch) Text("Disconnect before switching or adding vehicles.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (choose) AlertDialog(onDismissRequest = { choose = false }, title = { Text("Switch vehicle") }, text = {
        LazyColumn(Modifier.heightIn(max = 380.dp)) {
            items(registry.profiles, key = { it.id }) { p ->
                Row(Modifier.fillMaxWidth().clickable(enabled = canSwitch) {
                    choose = false
                    controller.selectVehicle(p.id)?.let(message)
                }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = p.id == active.id, onClick = {
                        choose = false
                        controller.selectVehicle(p.id)?.let(message)
                    }, enabled = canSwitch)
                    Column(Modifier.weight(1f)) {
                        Text(p.name, fontWeight = FontWeight.SemiBold)
                        Text(p.details, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = { choose = false }) { Text("Close") } })
    edit?.let { p ->
        var name by remember(p.id) { mutableStateOf(p.name) }
        var details by remember(p.id) { mutableStateOf(p.details) }
        val existing = registry.profiles.any { it.id == p.id }
        val duplicate = registry.profiles.any { it.id != p.id && it.name.equals(name.trim(), ignoreCase = true) }
        AlertDialog(onDismissRequest = { edit = null }, title = { Text(if (existing) "Edit vehicle" else "New vehicle") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it.take(100) }, label = { Text("Vehicle name") }, singleLine = true, isError = duplicate,
                    supportingText = { if (duplicate) Text("Name already exists") })
                OutlinedTextField(details, { details = it.take(500) }, label = { Text("Year, engine, trim, notes") }, minLines = 2)
                if (!existing) Text("The new vehicle starts with a separate default dashboard and empty history.", style = MaterialTheme.typography.bodySmall)
            }
        }, confirmButton = { Button(enabled = name.isNotBlank() && !duplicate && (existing || canSwitch), onClick = {
            val updated = p.copy(name = name.trim(), details = details.trim())
            val failure = if (existing) controller.editVehicle(updated) else controller.addVehicle(updated)
            if (failure != null) message(failure) else edit = null
        }) { Text("Save") } }, dismissButton = { TextButton(onClick = { edit = null }) { Text("Cancel") } })
    }
}
