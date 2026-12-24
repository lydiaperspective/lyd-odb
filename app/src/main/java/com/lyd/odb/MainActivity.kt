package com.lyd.odb

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

private val Mint = Color(0xFF50E3C2)
private val Amber = Color(0xFFFFC971)
private val SurfaceDark = Color(0xFF192227)
private val Muted = Color(0xFF9EADB5)
private val appColors = darkColorScheme(
    primary = Mint, onPrimary = Color(0xFF00382D), secondary = Amber,
    background = Color(0xFF101519), surface = SurfaceDark, onSurface = Color(0xFFEAF1F3),
    onBackground = Color(0xFFEAF1F3), surfaceVariant = Color(0xFF243238),
    onSurfaceVariant = Muted, outline = Color(0xFF52646C)
)

class MainActivity : ComponentActivity() {
    private val controller get() = (application as ObdApplication).controller
    private var adapters by mutableStateOf<List<Adapter>>(emptyList())
    private var adaptersError by mutableStateOf<String?>(null)
    private var pickerOpen by mutableStateOf(false)
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) loadAdapters() else adaptersError = "Bluetooth connection permission is required. You can enable it in Android app settings."
    }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* Foreground service may run even if denied. */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = appColors) {
                ObdApp(controller, ::openPicker, ::disconnect, ::share, ::shareCapabilities, ::toast)
                if (pickerOpen) AdapterPicker(adapters, adaptersError, controller.store.settings.collectAsState().value.adapterAddress,
                    onRefresh = ::openPicker,
                    onPair = { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
                    onSelect = ::connect,
                    onDismiss = { pickerOpen = false })
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (pickerOpen && hasBluetoothPermission()) loadAdapters()
        controller.refreshLogs()
    }

    private fun hasBluetoothPermission() = Build.VERSION.SDK_INT < 31 ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun openPicker() {
        pickerOpen = true
        if (hasBluetoothPermission()) loadAdapters()
        else permission.launch(Manifest.permission.BLUETOOTH_CONNECT)
    }

    private fun loadAdapters() {
        runCatching { controller.adapters() }.onSuccess { adapters = it; adaptersError = null }
            .onFailure { adapters = emptyList(); adaptersError = it.message ?: "Unable to list paired devices" }
    }

    private fun connect(adapter: Adapter) {
        if (!hasBluetoothPermission()) { openPicker(); return }
        pickerOpen = false
        runCatching {
            ContextCompat.startForegroundService(this, Intent(this, ConnectionService::class.java)
                .putExtra(ConnectionService.EXTRA_ADDRESS, adapter.address))
        }.onSuccess {
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.onFailure { toast(it.message ?: "Could not start connection") }
    }

    private fun disconnect() {
        controller.disconnect()
        stopService(Intent(this, ConnectionService::class.java))
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun shareCapabilities(report: CapabilityReport) {
        val content = buildString {
            appendLine("LYD OBD adapter capability report")
            appendLine("Tested UTC: ${report.testedAt}")
            appendLine("Adapter: ${report.adapterId ?: "Unknown"}")
            appendLine("Description: ${report.adapterDescription ?: "Unknown"}")
            appendLine("Protocol: ${report.protocol ?: "Unknown"} (${report.protocolNumber ?: "Unknown"})")
            appendLine("Adapter-reported voltage: ${report.voltage?.let { "$it V" } ?: "Not reported"}")
            appendLine("Vehicle identification: ${if (report.identity != null) "VIN verified (not included)" else "Unverified"}")
            appendLine()
            appendLine("Live data:")
            Signal.entries.forEach { appendLine("${it.title}: ${report.signals[it]?.label ?: "Not tested"}") }
            appendLine()
            appendLine("Diagnostic capabilities:")
            report.checks.forEach { appendLine("${it.title}: ${it.status.label} — ${it.detail}") }
        }
        runCatching {
            val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, content)
            startActivity(Intent.createChooser(intent, "Share adapter capability report"))
        }.onFailure { toast("Unable to share report: ${it.message}") }
    }

    private fun share(name: String) {
        val file = controller.logFile(name) ?: run { toast("Log no longer exists"); return }
        runCatching {
            val uri = FileProvider.getUriForFile(this, "${packageName}.files", file)
            val intent = Intent(Intent.ACTION_SEND).setType("text/csv").putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(intent, "Export vehicle log"))
        }.onFailure { toast("Unable to share log: ${it.message}") }
    }
}

private enum class Tab(val label: String, val symbol: String) {
    DASHBOARD("Dashboard", "◴"), FAULTS("Faults", "⚠"), LOGS("Logs", "▤"), SETTINGS("Settings", "⚙")
}
@Composable
private fun ObdApp(controller: ObdController, onConnect: () -> Unit, onDisconnect: () -> Unit, onShare: (String) -> Unit, onShareCapabilities: (CapabilityReport) -> Unit, onMessage: (String) -> Unit) {
    val state by controller.state.collectAsState()
    val settings by controller.store.settings.collectAsState()
    val logs by controller.logs.collectAsState()
    val scans by controller.diagnostics.scans.collectAsState()
    val reports by controller.capabilityStore.reports.collectAsState()
    var tab by rememberSaveable { mutableStateOf(Tab.DASHBOARD) }
    Scaffold(
        containerColor = appColors.background,
        bottomBar = {
            NavigationBar(containerColor = appColors.surface) {
                Tab.entries.forEach { item ->
                    NavigationBarItem(selected = tab == item, onClick = { tab = item },
                        icon = { Text(item.symbol, fontSize = 23.sp) }, label = { Text(item.label) })
                }
            }
        }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("LYD OBD", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold)
                    Text("2014 Hyundai Tucson GLS • 2.0L", style = MaterialTheme.typography.bodySmall, color = Muted)
                }
                if (state.phase == Phase.DISCONNECTED) Button(onClick = onConnect) { Text("Connect") }
                else OutlinedButton(onClick = onDisconnect) { Text(if (state.phase == Phase.CONNECTING) "Cancel" else "Disconnect") }
            }
            ConnectionStrip(state)
            Spacer(Modifier.height(14.dp))
            Box(Modifier.weight(1f)) {
                when (tab) {
                    Tab.DASHBOARD -> Dashboard(settings, state, controller.store, { controller.startLog()?.let(onMessage) }, controller::stopLog)
                    Tab.LOGS -> LogsScreen(state, logs, { controller.startLog()?.let(onMessage) }, controller::stopLog, onShare, {
                        if (controller.deleteLog(it)) onMessage("Log deleted") else onMessage("Unable to delete log")
                    })
                    Tab.FAULTS -> DiagnosticsScreen(state, scans,
                        scanNow = { controller.requestFaultScan()?.let(onMessage) },
                        clearCodes = { controller.requestClearCodes()?.let(onMessage) },
                        export = { scan -> runCatching { controller.diagnostics.export(scan) }.onSuccess(onShare).onFailure { onMessage("Export failed: ${it.message}") } },
                        exportAll = { runCatching { controller.diagnostics.exportAll() }.onSuccess(onShare).onFailure { onMessage("Export failed: ${it.message}") } },
                        delete = { id -> if (!controller.diagnostics.delete(id)) onMessage("Unable to delete scan") })
                    Tab.SETTINGS -> SettingsScreen(settings, state, controller.store, onConnect,
                        reports.firstOrNull { it.address == (state.adapterAddress ?: settings.adapterAddress) },
                        { controller.requestCapabilityTest()?.let(onMessage) }, onShareCapabilities)
                }
            }
        }
    }
}

@Composable
private fun ConnectionStrip(state: ConnectionState) {
    val color = when (state.phase) { Phase.CONNECTED -> Mint; Phase.CONNECTING -> Amber; else -> Muted }
    Surface(color = SurfaceDark, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(9.dp)) { drawCircle(color) }
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f)) {
                Text(state.message, color = color, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                if (state.phase == Phase.CONNECTED) {
                    val supported = CapabilityLogic.actualSupportCount(state.capabilities)
                    Text("$supported supported signals" + (state.sweepMs?.let { " • last sweep ${it} ms" } ?: ""), color = Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (state.phase == Phase.CONNECTING || state.diagnosticBusy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Amber)
            if (state.logging) Text("● REC", color = Amber, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun Dashboard(s: ObdSettings, state: ConnectionState, store: SettingsStore, startLog: () -> Unit, stopLog: () -> Unit) {
    var editing by rememberSaveable { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<Gauge?>(null) }
    var add by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Dashboard", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = { editing = !editing }) { Text(if (editing) "Done" else "Edit layout") }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (state.logging) Button(onClick = stopLog, colors = ButtonDefaults.buttonColors(containerColor = Amber, contentColor = Color.Black)) { Text("Stop recording") }
            else Button(onClick = startLog, enabled = state.phase == Phase.CONNECTED && !state.diagnosticBusy) { Text("Start recording") }
            OutlinedButton(onClick = { add = true }) { Text("+ Add display") }
        }
        Spacer(Modifier.height(10.dp))
        if (state.logging) Text("${state.samples} samples recorded", color = Amber, style = MaterialTheme.typography.bodySmall)
        LazyVerticalGrid(columns = GridCells.Adaptive(155.dp), modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(top = 5.dp, bottom = 16.dp)) {
            if (s.gauges.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                Text("No displays yet. Add a number or dial to start building your dashboard.", color = Muted, modifier = Modifier.padding(16.dp))
            }
            items(s.gauges, key = { it.id }) { gauge ->
                val index = s.gauges.indexOf(gauge)
                val reading = state.readings[gauge.signal]
                GaugeCard(gauge, reading, state, editing, onEdit = { dialog = gauge }, onRemove = {
                    store.update { it.copy(gauges = it.gauges.filterNot { g -> g.id == gauge.id }) }
                }, onMove = { delta ->
                    store.update {
                        val list = it.gauges.toMutableList()
                        val start = list.indexOfFirst { g -> g.id == gauge.id }
                        val end = start + delta
                        if (start in list.indices && end in list.indices) list.add(end, list.removeAt(start))
                        it.copy(gauges = list)
                    }
                }, canUp = index > 0, canDown = index < s.gauges.lastIndex)
            }
        }
    }
    if (add || dialog != null) GaugeDialog(dialog, state, onDismiss = { add = false; dialog = null }, onSave = { gauge ->
        store.update { current ->
            current.copy(gauges = if (dialog == null) current.gauges + gauge else current.gauges.map { if (it.id == gauge.id) gauge else it })
        }
        add = false; dialog = null
    })
}

@Composable
private fun GaugeCard(gauge: Gauge, reading: Reading?, state: ConnectionState, editing: Boolean, onEdit: () -> Unit,
                      onRemove: () -> Unit, onMove: (Int) -> Unit, canUp: Boolean, canDown: Boolean) {
    val signal = gauge.signal
    val status = when {
        state.phase != Phase.CONNECTED -> "Offline"
        state.diagnosticBusy -> "Diagnostic scan"
        state.capabilities[signal] == CapabilityStatus.UNAVAILABLE -> "Unavailable"
        reading == null && state.capabilities[signal] == CapabilityStatus.UNKNOWN -> "Not verified"
        reading == null && signal == Signal.ECONOMY && state.readings[Signal.SPEED]?.value == 0.0 -> "Stationary"
        reading == null -> "No reading"
        reading.estimated -> "Estimated"
        else -> "Live"
    }
    Surface(color = SurfaceDark, shape = MaterialTheme.shapes.large) {
        Column(Modifier.fillMaxWidth().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(signal.title, style = MaterialTheme.typography.labelLarge, color = Muted, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp))
            Box(Modifier.fillMaxWidth().height(104.dp), contentAlignment = Alignment.Center) {
                if (gauge.type == DisplayType.DIAL) Dial(signal, reading?.value)
                Column(horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = if (gauge.type == DisplayType.DIAL) Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp) else Modifier) {
                    val text = reading?.let { String.format(Locale.US, "%.${signal.precision}f", it.value) } ?: "—"
                    Text(text, fontWeight = FontWeight.Bold, fontSize = if (text.length > 6) 24.sp else 30.sp,
                        color = if (reading == null) Muted else Mint)
                    Text(signal.unit, color = Muted, fontSize = 13.sp)
                }
            }
            Text(status, color = if (reading?.estimated == true) Amber else if (reading != null) Mint else Muted, style = MaterialTheme.typography.labelSmall)
            if (editing) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Row(horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth()) {
                    TextButton(onClick = { onMove(-1) }, enabled = canUp, contentPadding = PaddingValues(0.dp), modifier = Modifier.weight(1f)) { Text("↑") }
                    TextButton(onClick = { onMove(1) }, enabled = canDown, contentPadding = PaddingValues(0.dp), modifier = Modifier.weight(1f)) { Text("↓") }
                    TextButton(onClick = onEdit, contentPadding = PaddingValues(0.dp), modifier = Modifier.weight(1f)) { Text("Edit") }
                    TextButton(onClick = onRemove, contentPadding = PaddingValues(0.dp), modifier = Modifier.weight(1f)) { Text("×", color = Amber) }
                }
            }
        }
    }
}

@Composable
private fun Dial(signal: Signal, value: Double?) {
    Canvas(Modifier.fillMaxSize()) {
        val radius = minOf(size.width / 2 - 10.dp.toPx(), size.height - 12.dp.toPx()).coerceAtLeast(1f)
        val center = Offset(size.width / 2, size.height - 7.dp.toPx())
        val start = 192f
        val sweep = 156f
        val topLeft = Offset(center.x - radius, center.y - radius)
        val arcSize = Size(radius * 2, radius * 2)
        val stroke = Stroke(width = 8.dp.toPx(), cap = StrokeCap.Round)
        drawArc(Color(0xFF34464D), start, sweep, false, topLeft, arcSize, style = stroke)
        val progress = value?.let { ((it - signal.min) / (signal.max - signal.min)).coerceIn(0.0, 1.0).toFloat() }
        if (progress != null) {
            drawArc(Mint, start, sweep * progress, false, topLeft, arcSize, style = stroke)
            val radians = Math.toRadians((start + progress * sweep).toDouble())
            drawCircle(Mint, 5.dp.toPx(), Offset(center.x + radius * cos(radians).toFloat(), center.y + radius * sin(radians).toFloat()))
        }
    }
}

@Composable
private fun GaugeDialog(existing: Gauge?, state: ConnectionState, onDismiss: () -> Unit, onSave: (Gauge) -> Unit) {
    var signal by remember(existing) { mutableStateOf(existing?.signal ?: Signal.RPM) }
    var type by remember(existing) { mutableStateOf(existing?.type ?: DisplayType.NUMBER) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (existing == null) "Add display" else "Edit display") }, text = {
        Column(Modifier.heightIn(max = 410.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DisplayType.entries.forEach { item ->
                    FilterChip(selected = type == item, onClick = { type = item }, label = { Text(if (item == DisplayType.DIAL) "Dial" else "Number") })
                }
            }
            Text("Data source", fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 8.dp))
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                Signal.entries.forEach { item ->
                    val status = state.capabilities[item]
                    val available = state.phase != Phase.CONNECTED || status != CapabilityStatus.UNAVAILABLE
                    Row(Modifier.fillMaxWidth().clickable(enabled = available) { signal = item }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = signal == item, onClick = { signal = item }, enabled = available)
                        Column(Modifier.weight(1f)) {
                            Text(item.title, color = if (available) MaterialTheme.colorScheme.onSurface else Muted)
                            Text(item.unit + if (state.phase == Phase.CONNECTED) " • ${status?.label ?: "Not verified"}" else "",
                                color = Muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }, confirmButton = { Button(onClick = { onSave(existing?.copy(signal = signal, type = type) ?: Gauge(signal = signal, type = type)) }, enabled = state.phase != Phase.CONNECTED || state.capabilities[signal] != CapabilityStatus.UNAVAILABLE) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
private fun SettingsScreen(s: ObdSettings, state: ConnectionState, store: SettingsStore, onConnect: () -> Unit,
                           lastReport: CapabilityReport?, testCapabilities: () -> Unit, shareCapabilities: (CapabilityReport) -> Unit) {
    val report = state.capabilityReport ?: lastReport
    val statuses = when (state.phase) {
        Phase.CONNECTED -> state.capabilities
        Phase.DISCONNECTED -> report?.signals.orEmpty()
        Phase.CONNECTING -> emptyMap()
    }
    val effective = CapabilityLogic.enabledSelection(s.logged, statuses)
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { Text("Settings", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
        item {
            Section("Vehicle") {
                Text("2014 Hyundai Tucson GLS", fontWeight = FontWeight.SemiBold)
                Text("2.0L gasoline • FWD • 6-speed manual", color = Muted)
                Text("Standard OBD-II • Metric units", color = Muted)
            }
        }
        item {
            Section("Adapter") {
                Text(s.adapterAddress?.let { "Last connected: $it" } ?: "No adapter saved", color = Muted)
                Text("Pair your Bluetooth Classic ELM327-compatible reader in Android Bluetooth settings first.", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = onConnect, enabled = state.phase == Phase.DISCONNECTED) { Text("Choose paired adapter") }
            }
        }
        item {
            Section("Adapter capabilities") {
                CapabilityPanel(state, report, statuses, testCapabilities, shareCapabilities)
            }
        }
        item {
            Section("Sampling interval") {
                Text("Target once every ${s.intervalMs / 1000.0} s", color = Mint, fontWeight = FontWeight.SemiBold)
                val intervals = listOf(250L, 500L, 1000L, 2000L, 5000L)
                Slider(value = intervals.indexOf(s.intervalMs).coerceAtLeast(0).toFloat(),
                    onValueChange = { index -> store.update { it.copy(intervalMs = intervals[kotlin.math.round(index).toInt().coerceIn(0, 4)]) } },
                    valueRange = 0f..4f, steps = 3)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("250 ms", color = Muted, style = MaterialTheme.typography.labelSmall)
                    Text("5 s", color = Muted, style = MaterialTheme.typography.labelSmall)
                }
                Text("A sweep queries selected signals one at a time. Actual sample frequency depends on adapter and ECU response speed.", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
        item {
            Text("Logging signals (${effective.size})", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            Text(if (state.logging) "Stop recording to change the columns." else "Only checked signals are written to CSV. Unavailable signals are automatically excluded for this profile.",
                color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        items(Signal.entries, key = { it.name }) { signal ->
            val status = statuses[signal]
            val unavailable = status == CapabilityStatus.UNAVAILABLE
            val checked = signal in effective
            val enabled = !unavailable && !state.logging && !state.capabilityTesting
            val toggle = { value: Boolean -> store.update { it.copy(logged = if (value) it.logged + signal else it.logged - signal) } }
            Surface(color = SurfaceDark, shape = MaterialTheme.shapes.medium) {
                Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { toggle(!checked) }.padding(horizontal = 12.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(signal.title, color = if (unavailable) Muted else MaterialTheme.colorScheme.onSurface)
                        val availability = status?.label ?: "Check after connecting"
                        Text("${signal.unit} • $availability", style = MaterialTheme.typography.bodySmall,
                            color = if (unavailable) Amber else Muted)
                        if (unavailable && signal in s.logged) Text("Automatically excluded", color = Muted, style = MaterialTheme.typography.labelSmall)
                    }
                    Checkbox(checked = checked, onCheckedChange = toggle, enabled = enabled)
                }
            }
        }
        item {
            Section("Fault-code logging") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Scan on connection")
                        Text("Save stored, pending and permanent codes when connecting.", color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = s.scanOnConnect, onCheckedChange = { value -> store.update { it.copy(scanOnConnect = value) } })
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Scan during recording")
                        Text("At recording start and every 60 seconds; may briefly interrupt live samples.", color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = s.scanWhileRecording, onCheckedChange = { value -> store.update { it.copy(scanWhileRecording = value) } })
                }
            }
        }
        item {
            Section("Fuel economy") {
                Text("Uses ECU fuel rate when available. Otherwise, estimates fuel use from mass airflow and gasoline assumptions. Economy is unavailable while stationary; if neither fuel rate nor airflow is reported, it is unavailable altogether.", style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }
        item {
            Text("Use and configure the dashboard only while safely parked. Standard OBD diagnostics; clearing codes requires explicit confirmation. No actuator or ECU programming commands.", style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(color = SurfaceDark, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun LogsScreen(state: ConnectionState, logs: List<SavedLog>, start: () -> Unit, stop: () -> Unit, share: (String) -> Unit, delete: (String) -> Unit) {
    var confirm by remember { mutableStateOf<String?>(null) }
    val dateFormat = remember { DateTimeFormatter.ofPattern("MMM d, yyyy • HH:mm").withZone(ZoneId.systemDefault()) }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Drive logs", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                if (state.logging) Button(onClick = stop) { Text("Stop") }
                else Button(onClick = start, enabled = state.phase == Phase.CONNECTED && !state.diagnosticBusy) { Text("Record") }
            }
        }
        item {
            Section(if (state.logging) "Recording" else "CSV data logs") {
                Text(if (state.logging) "${state.samples} samples • logging continues when the app is backgrounded" else "Start a recording after connecting. Completed files can be exported to a spreadsheet or saved locally.", color = Muted)
            }
        }
        if (logs.isEmpty()) item { Text("No recordings yet", color = Muted, modifier = Modifier.padding(12.dp)) }
        items(logs, key = { it.name }) { log ->
            val active = state.activeLog == log.name
            Section(if (active) "Current recording" else dateFormat.format(Instant.ofEpochMilli(log.modified))) {
                Text(log.name, color = Muted, style = MaterialTheme.typography.bodySmall)
                Text(if (active) "${state.samples} samples" else String.format(Locale.US, "%.1f KB", log.bytes / 1024.0), color = Muted)
                if (!active) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { share(log.name) }) { Text("Export CSV") }
                    TextButton(onClick = { confirm = log.name }) { Text("Delete", color = Amber) }
                }
            }
        }
    }
    confirm?.let { name ->
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text("Delete this log?") }, text = { Text("This removes the local CSV file.") },
            confirmButton = { TextButton(onClick = { delete(name); confirm = null }) { Text("Delete", color = Amber) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } })
    }
}

@Composable
private fun AdapterPicker(adapters: List<Adapter>, error: String?, last: String?, onRefresh: () -> Unit,
                          onPair: () -> Unit, onSelect: (Adapter) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Connect Bluetooth adapter") }, text = {
        Column(Modifier.heightIn(max = 370.dp)) {
            Text("Choose your paired OBD-II reader. Turn the vehicle ignition on before connecting.", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(12.dp))
            if (error != null) Text(error, color = Amber)
            if (adapters.isEmpty() && error == null) Text("No paired devices found.", color = Muted)
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                adapters.sortedByDescending { it.address == last }.forEach { adapter ->
                    Column(Modifier.fillMaxWidth().clickable { onSelect(adapter) }.padding(vertical = 12.dp)) {
                        Text(adapter.name, fontWeight = FontWeight.Bold)
                        Text(adapter.address + if (adapter.address == last) " • Last connected" else "", color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    HorizontalDivider()
                }
            }
            TextButton(onClick = onPair) { Text("Open Android Bluetooth settings") }
        }
    }, confirmButton = { TextButton(onClick = onRefresh) { Text("Refresh") } }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}
