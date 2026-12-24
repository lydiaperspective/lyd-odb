package com.lyd.odb

import android.Manifest
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

@Composable
internal fun AutoRecordingPanel(controller: ObdController, phase: Phase, message: (String) -> Unit, refreshPermissions: () -> Unit) {
    val context = LocalContext.current
    val profiles by controller.vehicles.state.collectAsState()
    val profile = profiles.active
    val config = profile.autoStart
    var configuring by remember { mutableStateOf(false) }
    var devices by remember { mutableStateOf<List<Adapter>>(emptyList()) }
    var deviceError by remember { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var associationPending by remember { mutableStateOf(false) }
    val authorized = remember(config.triggerAddress, revision) { companionAuthorized(context, config.triggerAddress) }
    val notificationGranted = remember(revision) {
        Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
    fun refresh() {
        runCatching { controller.adapters() }.onSuccess { devices = it; deviceError = null }
            .onFailure { deviceError = it.message ?: "Unable to list paired devices" }
        revision++
        refreshPermissions()
    }
    val bluetooth = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { revision++; refreshPermissions() }
    val associate = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        associationPending = false
        revision++
        refreshPermissions()
        if (!companionAuthorized(context, config.triggerAddress)) message("Background authorization was not granted. Notification-triggered starts remain available.")
    }
    val canEdit = phase == Phase.DISCONNECTED
    Text(if (config.enabled) "Enabled for ${profile.name}" else "Automatic connection disabled",
        color = if (config.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
    if (config.triggerAddress != null) Text("Trigger: ${config.triggerName.ifBlank { config.triggerAddress.orEmpty() }}")
    if (config.adapterAddress != null) Text("OBD reader: ${config.adapterName.ifBlank { config.adapterAddress.orEmpty() }}")
    Text(if (config.record) "Uses this vehicle's checked logging signals and sampling interval." else "Automatically connects without starting a CSV recording.",
        style = MaterialTheme.typography.bodySmall)
    OutlinedButton(onClick = {
        configuring = true
        if (Build.VERSION.SDK_INT >= 31 && ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
            bluetooth.launch(Manifest.permission.BLUETOOTH_CONNECT)
        else refresh()
    }, enabled = canEdit, modifier = Modifier.fillMaxWidth()) { Text("Configure auto-connect & recording") }
    if (config.enabled && Build.VERSION.SDK_INT >= 31) {
        Text(if (authorized) "Companion background authorization granted" else "Background authorization needed for unattended starts.", style = MaterialTheme.typography.bodySmall)
        if (!authorized) OutlinedButton(onClick = {
            val address = config.triggerAddress
            if (address != null) {
                runCatching {
                    val manager = context.getSystemService(CompanionDeviceManager::class.java) ?: error("Companion device setup is unavailable")
                    val request = AssociationRequest.Builder()
                        .addDeviceFilter(BluetoothDeviceFilter.Builder().setAddress(address).build())
                        .setSingleDevice(true).build()
                    val callback = object : CompanionDeviceManager.Callback() {
                        private fun launchChooser(sender: IntentSender) {
                            associationPending = false
                            associate.launch(IntentSenderRequest.Builder(sender).build())
                        }
                        @Deprecated("Legacy Android callback")
                        override fun onDeviceFound(chooserLauncher: IntentSender) { launchChooser(chooserLauncher) }
                        override fun onAssociationPending(intentSender: IntentSender) { launchChooser(intentSender) }
                        override fun onFailure(error: CharSequence?) {
                            associationPending = false
                            revision++
                            message(error?.toString() ?: "Companion association failed")
                        }
                    }
                    associationPending = true
                    if (Build.VERSION.SDK_INT >= 33) manager.associate(request, context.mainExecutor, callback)
                    else {
                        @Suppress("DEPRECATION")
                        manager.associate(request, callback, Handler(Looper.getMainLooper()))
                    }
                }.onFailure { associationPending = false; message("Authorization failed: ${it.message}") }
            }
        }, enabled = canEdit && !associationPending, modifier = Modifier.fillMaxWidth()) { Text(if (associationPending) "Looking for device…" else "Authorize background start") }
    }
    if (!notificationGranted && Build.VERSION.SDK_INT >= 33) Button(onClick = { notifications.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Allow notifications") }
    Text("Use a device Android connects to automatically, such as your car stereo. A typical OBD adapter does not connect on its own simply because it is nearby.", style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (configuring) {
        var draft by remember(profile.id) { mutableStateOf(config) }
        val duplicate = draft.enabled && profiles.profiles.any {
            it.id != profile.id && it.autoStart.enabled && it.autoStart.triggerAddress.equals(draft.triggerAddress, true)
        }
        val valid = !draft.enabled || (validBluetoothAddress(draft.triggerAddress) && validBluetoothAddress(draft.adapterAddress) && !duplicate)
        AlertDialog(onDismissRequest = { configuring = false }, title = { Text("Automatic recording") }, text = {
            Column(Modifier.heightIn(max = 500.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AutoToggle("Enable auto-connect", draft.enabled) { draft = draft.copy(enabled = it) }
                Text("When a paired trigger device connects, the app selects this vehicle and tries the configured OBD reader.", style = MaterialTheme.typography.bodySmall)
                deviceError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                TextButton(onClick = {
                    if (Build.VERSION.SDK_INT >= 31 && ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
                        bluetooth.launch(Manifest.permission.BLUETOOTH_CONNECT)
                    else refresh()
                }) { Text("Refresh paired devices") }
                DeviceChoice("Trigger device", draft.triggerName.ifBlank { draft.triggerAddress.orEmpty() }, devices) {
                    draft = draft.copy(triggerAddress = it.address, triggerName = it.name)
                }
                DeviceChoice("Bluetooth OBD adapter", draft.adapterName.ifBlank { draft.adapterAddress.orEmpty() }, devices) {
                    draft = draft.copy(adapterAddress = it.address, adapterName = it.name)
                }
                AutoToggle("Start CSV recording automatically", draft.record) { draft = draft.copy(record = it) }
                AutoToggle("Stop recording & disconnect when trigger disconnects", draft.disconnectOnTriggerLoss) { draft = draft.copy(disconnectOnTriggerLoss = it) }
                if (draft.triggerAddress != null && draft.triggerAddress.equals(draft.adapterAddress, true))
                    Text("This requires an actual Android Bluetooth connection to that adapter. Pairing or powering the reader alone may not trigger it.", style = MaterialTheme.typography.bodySmall)
                if (duplicate) Text("Another enabled vehicle uses this trigger. Choose a unique trigger.", color = MaterialTheme.colorScheme.error)
                Text("The app never switches vehicles or interrupts an existing session on a Bluetooth event.", style = MaterialTheme.typography.bodySmall)
            }
        }, confirmButton = { Button(enabled = canEdit && valid, onClick = {
            val failure = controller.editVehicle(profile.copy(autoStart = draft))
            if (failure == null) { configuring = false; revision++ } else message(failure)
        }) { Text("Save") } }, dismissButton = { TextButton(onClick = { configuring = false }) { Text("Cancel") } })
    }
}

@Composable
private fun AutoToggle(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun DeviceChoice(label: String, selected: String, devices: List<Adapter>, choose: (Adapter) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Text(label, style = MaterialTheme.typography.labelMedium)
    Box {
        OutlinedButton(onClick = { open = true }, enabled = devices.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
            Text(selected.ifBlank { "Choose paired device" })
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            devices.forEach { adapter ->
                DropdownMenuItem(text = { Column { Text(adapter.name); Text(adapter.address, style = MaterialTheme.typography.bodySmall) } },
                    onClick = { open = false; choose(adapter) })
            }
        }
    }
}
