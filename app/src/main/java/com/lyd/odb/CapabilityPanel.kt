package com.lyd.odb

import androidx.compose.foundation.layout.*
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
fun CapabilityPanel(
    state: ConnectionState,
    report: CapabilityReport?,
    statuses: Map<Signal, CapabilityStatus>,
    onTest: () -> Unit,
    onShare: (CapabilityReport) -> Unit,
    dump: CapabilityDump?,
    onDetailedTest: () -> Unit,
    onSaveDump: (CapabilityDump) -> Unit,
    onShareDump: (CapabilityDump) -> Unit
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val amber = MaterialTheme.colorScheme.secondary
    val mint = MaterialTheme.colorScheme.primary
    var showDetails by rememberSaveable { mutableStateOf(false) }
    val formatter = remember { DateTimeFormatter.ofPattern("MMM d, yyyy • HH:mm").withZone(ZoneId.systemDefault()) }
    Text("Run a read-only test with the vehicle safely parked, ignition on and preferably engine off. Checks may take a minute.", style = MaterialTheme.typography.bodySmall, color = muted)
    Button(onClick = onTest, enabled = state.phase == Phase.CONNECTED && !state.diagnosticBusy && !state.logging,
        modifier = Modifier.fillMaxWidth()) { Text(if (report != null) "Retest capabilities" else "Test adapter capabilities") }
    OutlinedButton(onClick = onDetailedTest, enabled = state.phase == Phase.CONNECTED && !state.diagnosticBusy && !state.logging,
        modifier = Modifier.fillMaxWidth()) { Text("Detailed test & capture diagnostic dump") }
    Text("The detailed test samples additional supported PIDs, freeze-frame and onboard monitor results, and ECU addresses. It may take several minutes.", style = MaterialTheme.typography.bodySmall, color = muted)
    if (state.phase != Phase.CONNECTED) Text("Connect to your OBD-II adapter first.", style = MaterialTheme.typography.bodySmall, color = muted)
    if (state.logging) Text("Stop recording before testing.", style = MaterialTheme.typography.bodySmall, color = muted)
    if (state.capabilityTesting) LinearProgressIndicator(Modifier.fillMaxWidth())
    state.capabilityMessage?.let { Text(it, color = if (state.capabilityTesting) muted else mint, style = MaterialTheme.typography.bodySmall) }
    if (dump != null) {
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        Text("Latest diagnostic dump", fontWeight = FontWeight.SemiBold)
        Text("${formatter.format(dump.startedAt)} • ${if (dump.detailed) "Detailed" else "Standard"} • ${if (dump.completed) "Completed" else "Interrupted"}", color = muted, style = MaterialTheme.typography.bodySmall)
        Text("${dump.entries.size} captured command/reply exchanges" + if (dump.truncated) " • capture limit reached" else "", color = muted)
        Text("VIN response is omitted. Review the file before sharing; other raw ECU and adapter data may be identifying.", color = muted, style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onSaveDump(dump) }, modifier = Modifier.weight(1f)) { Text("Save file") }
            OutlinedButton(onClick = { onShareDump(dump) }, modifier = Modifier.weight(1f)) { Text("Share file") }
        }
    }
    if (statuses.isNotEmpty()) {
        val verified = statuses.values.count { it == CapabilityStatus.VERIFIED }
        val unavailable = statuses.values.count { it == CapabilityStatus.UNAVAILABLE }
        val unconfirmed = statuses.size - verified - unavailable
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                Text("$verified", color = mint, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("Verified", color = muted, style = MaterialTheme.typography.labelSmall)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                Text("$unavailable", color = amber, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("Unavailable", color = muted, style = MaterialTheme.typography.labelSmall)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                Text("$unconfirmed", color = muted, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("Unconfirmed", color = muted, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
    if (report != null) {
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        val matched = state.phase == Phase.CONNECTED && state.capabilityReport != null
        Text(if (matched) "Last capability test • matching profile" else "Last saved report • historical", fontWeight = FontWeight.SemiBold)
        Text(formatter.format(report.testedAt), style = MaterialTheme.typography.bodySmall, color = muted)
        Text("Adapter: ${report.adapterId ?: "Not identified"}", fontWeight = FontWeight.Medium)
        report.adapterDescription?.let { Text(it, color = muted, style = MaterialTheme.typography.bodySmall) }
        Text("Protocol: ${report.protocol ?: "Unknown"} (${report.protocolNumber ?: "—"})", color = muted)
        report.voltage?.let { Text("Adapter-reported voltage: $it V (at test time)", color = muted) }
        Text(report.identity?.let { "Vehicle VIN ending ${it.suffix}" } ?: "Vehicle identity not verified; results are historical after disconnect.", color = muted, style = MaterialTheme.typography.bodySmall)
        if (!matched && state.phase == Phase.CONNECTED) Text("This report was not matched to the connected vehicle. Current options use fresh ECU discovery; retest to update.", color = amber, style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(onClick = { showDetails = !showDetails }) { Text(if (showDetails) "Hide details" else "View details") }
            TextButton(onClick = { onShare(report) }) { Text("Share report") }
        }
        if (showDetails) {
            for (check in report.checks) {
                HorizontalDivider(Modifier.padding(vertical = 2.dp))
                Text(check.title, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyMedium)
                Text("${check.status.label} • ${check.detail}", color = if (check.status == CapabilityStatus.VERIFIED) mint else muted,
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    Text("Unavailable logging fields are unchecked for this profile but your preferences are retained for supported adapters and vehicles. A missing response alone is inconclusive. No active tests or code clearing are performed.", color = muted, style = MaterialTheme.typography.bodySmall)
}
