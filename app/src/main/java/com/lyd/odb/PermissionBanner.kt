package com.lyd.odb

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

internal data class PermissionNeeds(
    val bluetooth: Boolean,
    val notifications: Boolean,
    val automatic: Boolean
) {
    val any get() = bluetooth || notifications || automatic
}

@Composable
internal fun PermissionBanner(needs: PermissionNeeds, onBluetooth: () -> Unit, onNotifications: () -> Unit,
                              onAppSettings: () -> Unit, onAutomatic: () -> Unit) {
    if (!needs.any) return
    Surface(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Permissions needed", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.onSecondaryContainer, style = MaterialTheme.typography.titleSmall)
                if (needs.bluetooth || needs.notifications)
                    TextButton(onClick = onAppSettings, contentPadding = PaddingValues(horizontal = 4.dp)) { Text("App settings") }
            }
            if (needs.bluetooth) PermissionRow("Bluetooth access", "Connect to the OBD reader", "Allow", onBluetooth)
            if (needs.notifications) PermissionRow("Notifications", "Recording controls & vehicle warnings", "Allow", onNotifications)
            if (needs.automatic) PermissionRow("Background auto-start", "Authorize the configured trigger device", "Set up", onAutomatic)
        }
    }
}

@Composable
private fun PermissionRow(title: String, detail: String, action: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer)
            Text(detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
        }
        TextButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 8.dp)) { Text(action) }
    }
}
