package com.lyd.odb

import android.Manifest
import android.content.Intent
import android.content.ClipData
import android.content.pm.PackageManager
import android.net.Uri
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
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.app.NotificationManagerCompat
import java.io.File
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
    private var permissionRevision by mutableIntStateOf(0)
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        permissionRevision++
        if (it) { if (pickerOpen) loadAdapters() }
        else adaptersError = "Bluetooth connection permission is required. You can enable it in Android app settings."
    }
    private var restoreUri by mutableStateOf<Uri?>(null)
    private val exportBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        uri?.let { controller.runBackup(it, false) }
    }
    private var pendingDumpName: String? = null
    private val saveDump = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val name = pendingDumpName
        pendingDumpName = null
        if (uri != null && name != null) {
            runCatching {
                val file = File(File(cacheDir, "diagnostic_exports"), name)
                require(name == file.name && file.isFile) { "Diagnostic dump no longer available" }
                val output = contentResolver.openOutputStream(uri, "wt") ?: error("Could not open destination")
                output.use { out -> file.inputStream().use { it.copyTo(out) } }
                toast("Diagnostic dump saved")
            }.onFailure { toast("Could not save diagnostic dump: ${it.message}") }
        }
    }
    private val importBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        restoreUri = uri
    }
    private fun chooseBackupDestination() = exportBackup.launch("lyd-odb-backup-${java.time.LocalDate.now()}.zip")
    private fun chooseBackupSource() = importBackup.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))

    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { permissionRevision++ }

    private fun askBluetooth() {
        if (Build.VERSION.SDK_INT >= 31 && !hasBluetoothPermission()) permission.launch(Manifest.permission.BLUETOOTH_CONNECT)
    }
    private fun askNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        else openNotificationSettings()
    }
    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }
    private fun openNotificationSettings() {
        runCatching { startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)) }
            .onFailure { openAppSettings() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingDumpName = savedInstanceState?.getString("pending_dump_name")
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = appColors) {
                val version by controller.vehicleDataVersion.collectAsState()
                val registry by controller.vehicles.state.collectAsState()
                val busy by controller.backupBusy.collectAsState()
                val backupMessage by controller.backupMessage.collectAsState()
                val missing = remember(permissionRevision, registry.active.autoStart) {
                    PermissionNeeds(
                        bluetooth = !hasBluetoothPermission(),
                        notifications = !NotificationManagerCompat.from(this@MainActivity).areNotificationsEnabled() ||
                            (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED),
                        automatic = registry.active.autoStart.enabled && Build.VERSION.SDK_INT >= 31 && !companionAuthorized(this@MainActivity, registry.active.autoStart.triggerAddress)
                    )
                }
                key(registry.activeId, version) {
                    ObdApp(controller, ::openPicker, ::disconnect, ::share, ::shareCapabilities, ::saveDiagnosticDump, ::shareDiagnosticDump, ::toast, ::chooseBackupDestination, ::chooseBackupSource,
                        missing, ::askBluetooth, ::askNotifications, ::openAppSettings, { permissionRevision++ })
                }
                if (busy) AlertDialog(onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
                    title = { Text("Processing backup…") },
                    text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("Keep the app open until this finishes.")
                    } }, confirmButton = {})
                backupMessage?.let { result ->
                    AlertDialog(onDismissRequest = { controller.backupMessage.value = null }, title = { Text("Backup & restore") },
                        text = { Text(result) }, confirmButton = { TextButton(onClick = { controller.backupMessage.value = null }) { Text("OK") } })
                }
                restoreUri?.let { uri ->
                    AlertDialog(onDismissRequest = { restoreUri = null }, title = { Text("Replace all app data?") },
                        text = { Text("Import replaces every vehicle profile, dashboard, setting, log, warning, fault scan, maintenance record and photo with those in this ZIP. Export a current backup first. The file is validated before replacement.") },
                        confirmButton = { Button(onClick = { restoreUri = null; controller.runBackup(uri, true) }) { Text("Restore backup") } },
                        dismissButton = { TextButton(onClick = { restoreUri = null }) { Text("Cancel") } })
                }
                if (pickerOpen) AdapterPicker(adapters, adaptersError, controller.store.settings.collectAsState().value.adapterAddress,
                    onRefresh = ::openPicker,
                    onPair = { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
                    onSelect = ::connect,
                    onDismiss = { pickerOpen = false })
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("pending_dump_name", pendingDumpName)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        permissionRevision++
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

    private fun diagnosticDumpFile(dump: CapabilityDump): File {
        val dir = File(cacheDir, "diagnostic_exports")
        check(dir.isDirectory || dir.mkdirs()) { "Could not create export directory" }
        val version = packageManager.getPackageInfo(packageName, 0).versionName ?: "Unknown"
        return File(dir, dump.filename()).apply { writeText(dump.render(version, Build.VERSION.SDK_INT)) }
    }

    private fun saveDiagnosticDump(dump: CapabilityDump) {
        runCatching {
            pendingDumpName = diagnosticDumpFile(dump).name
            saveDump.launch(checkNotNull(pendingDumpName))
        }.onFailure { pendingDumpName = null; toast("Could not export diagnostic dump: ${it.message}") }
    }

    private fun shareDiagnosticDump(dump: CapabilityDump) {
        runCatching {
            val file = diagnosticDumpFile(dump)
            val uri = FileProvider.getUriForFile(this, "${packageName}.files", file)
            val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .apply { clipData = ClipData.newUri(contentResolver, file.name, uri) }
            startActivity(Intent.createChooser(intent, "Share diagnostic dump"))
        }.onFailure { toast("Could not share diagnostic dump: ${it.message}") }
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
    DASHBOARD("Dashboard", "◴"), FAULTS("Faults", "⚠"), WARNINGS("Warnings", "!"), LOGS("Logs", "▤"), MAINTENANCE("Maint.", "🔧"), SETTINGS("Settings", "⚙")
}
@Composable
private fun ObdApp(controller: ObdController, onConnect: () -> Unit, onDisconnect: () -> Unit, onShare: (String) -> Unit, onShareCapabilities: (CapabilityReport) -> Unit, onSaveDump: (CapabilityDump) -> Unit, onShareDump: (CapabilityDump) -> Unit, onMessage: (String) -> Unit, onExportBackup: () -> Unit, onImportBackup: () -> Unit, permissionNeeds: PermissionNeeds, onBluetoothPermission: () -> Unit, onNotificationPermission: () -> Unit, onAppSettings: () -> Unit, refreshPermissionStatus: () -> Unit) {
    val registry by controller.vehicles.state.collectAsState()
    val state by controller.state.collectAsState()
    val settings by controller.store.settings.collectAsState()
    val logs by controller.logs.collectAsState()
    val scans by controller.diagnostics.scans.collectAsState()
    val reports by controller.capabilityStore.reports.collectAsState()
    val dump by controller.capabilityStore.dump.collectAsState()
    val warnings by controller.warningStore.state.collectAsState()
    val lastReport = reports.firstOrNull { it.address == (state.adapterAddress ?: settings.adapterAddress) }
    val dashboardSignals = CapabilityLogic.verifiedDashboardSignals(when (state.phase) {
        Phase.CONNECTED -> state.capabilities
        Phase.DISCONNECTED -> lastReport?.signals.orEmpty()
        Phase.CONNECTING -> emptyMap()
    })
    var tab by rememberSaveable { mutableStateOf(Tab.DASHBOARD) }
    var showVehicles by rememberSaveable { mutableStateOf(false) }
    var jumpToAutomation by remember { mutableStateOf(false) }
    var maintenanceDraft by remember { mutableStateOf<MaintenanceRecord?>(null) }
    Scaffold(
        containerColor = appColors.background,
        bottomBar = {
            NavigationBar(containerColor = appColors.surface) {
                Tab.entries.forEach { item ->
                    NavigationBarItem(selected = tab == item, onClick = { tab = item },
                        icon = {
                            if (item == Tab.WARNINGS && warnings.active.isNotEmpty())
                                BadgedBox(badge = { Badge { Text(warnings.active.size.toString()) } }) { Text(item.symbol, fontSize = 23.sp) }
                            else Text(item.symbol, fontSize = 23.sp)
                        }, label = { Text(item.label, fontSize = 10.sp, maxLines = 1) })
                }
            }
        }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("LYD OBD", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold)
                    Surface(
                        onClick = { showVehicles = true },
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.padding(top = 3.dp, end = 8.dp)
                    ) {
                        Row(Modifier.heightIn(min = 40.dp).padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(registry.active.name, style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                            Text("▾", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
                if (state.phase == Phase.DISCONNECTED) Button(onClick = onConnect) { Text("Connect") }
                else OutlinedButton(onClick = onDisconnect) { Text(if (state.phase == Phase.CONNECTING) "Cancel" else "Disconnect") }
            }
            PermissionBanner(permissionNeeds, onBluetoothPermission, onNotificationPermission, onAppSettings,
                onAutomatic = { jumpToAutomation = true; tab = Tab.SETTINGS })
            ConnectionStrip(state)
            Spacer(Modifier.height(14.dp))
            Box(Modifier.weight(1f)) {
                when (tab) {
                    Tab.DASHBOARD -> Dashboard(settings, state, dashboardSignals, controller.store, { controller.startLog()?.let(onMessage) }, controller::stopLog)
                    Tab.WARNINGS -> WarningsScreen(state, settings.monitorWarnings, warnings,
                        controller::dismissWarning, controller::ignoreWarning, controller::unignoreWarning, addMaintenance = { warning ->
                            maintenanceDraft = MaintenanceRecord(kind = MaintenanceKind.ORDER, title = warning.rule.title,
                                source = MaintenanceSource("Warning", warning.rule.name, "${warning.detectedAt} • ${warning.evidence}\n${warning.rule.detail}\nWarning occurrence: ${warning.id}"),
                                notes = warning.rule.nextStep)
                            tab = Tab.MAINTENANCE
                        })
                    Tab.MAINTENANCE -> MaintenanceScreen(controller.maintenanceStore, maintenanceDraft, { maintenanceDraft = null }, onMessage)
                    Tab.LOGS -> LogsScreen(state, logs, { controller.startLog()?.let(onMessage) }, controller::stopLog, onShare, {
                        if (controller.deleteLog(it)) onMessage("Log deleted") else onMessage("Unable to delete log")
                    })
                    Tab.FAULTS -> DiagnosticsScreen(state, scans,
                        scanNow = { controller.requestFaultScan()?.let(onMessage) },
                        clearCodes = { controller.requestClearCodes()?.let(onMessage) },
                        export = { scan -> runCatching { controller.diagnostics.export(scan) }.onSuccess(onShare).onFailure { onMessage("Export failed: ${it.message}") } },
                        exportAll = { runCatching { controller.diagnostics.exportAll() }.onSuccess(onShare).onFailure { onMessage("Export failed: ${it.message}") } },
                        delete = { id -> if (!controller.diagnostics.delete(id)) onMessage("Unable to delete scan") },
                        addMaintenance = { scan, category, fault ->
                            maintenanceDraft = MaintenanceRecord(kind = MaintenanceKind.ORDER, title = "Investigate ${fault.code}",
                                source = MaintenanceSource("Fault code", fault.code,
                                    "${category.label} • ${scan.time} • Scan ${scan.id}" + (fault.ecu?.let { " • ECU $it" } ?: "") + "\n" +
                                        (FaultDecoder.description(fault.code) ?: "Verify the code for this vehicle.")),
                                notes = "Diagnose before replacing parts.")
                            tab = Tab.MAINTENANCE
                        })
                    Tab.SETTINGS -> SettingsScreen(settings, state, controller.store, onConnect,
                        lastReport,
                        { controller.requestCapabilityTest()?.let(onMessage) }, onShareCapabilities, dump,
                        { controller.requestCapabilityTest(detailed = true)?.let(onMessage) }, onSaveDump, onShareDump, controller, onMessage, onExportBackup, onImportBackup, refreshPermissionStatus, jumpToAutomation, { jumpToAutomation = false })
                }
            }
        }
    }
    if (showVehicles) VehicleProfilePicker(controller, state.phase, onMessage) { showVehicles = false }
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
                state.autoRecordError?.let { Text(it, color = Amber, style = MaterialTheme.typography.bodySmall) }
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
internal fun GaugeCard(gauge: Gauge, reading: Reading?, state: ConnectionState, editing: Boolean, onEdit: () -> Unit,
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
private fun SettingsScreen(s: ObdSettings, state: ConnectionState, store: SettingsStore, onConnect: () -> Unit,
                           lastReport: CapabilityReport?, testCapabilities: () -> Unit, shareCapabilities: (CapabilityReport) -> Unit,
                           dump: CapabilityDump?, detailedTest: () -> Unit, saveDump: (CapabilityDump) -> Unit, shareDump: (CapabilityDump) -> Unit,
                           controller: ObdController, onMessage: (String) -> Unit, exportBackup: () -> Unit, importBackup: () -> Unit, refreshPermissionStatus: () -> Unit, jumpToAutomation: Boolean, consumedJump: () -> Unit) {
    val report = state.capabilityReport ?: lastReport
    val statuses = when (state.phase) {
        Phase.CONNECTED -> state.capabilities
        Phase.DISCONNECTED -> report?.signals.orEmpty()
        Phase.CONNECTING -> emptyMap()
    }
    val effective = CapabilityLogic.enabledSelection(s.logged, statuses)
    val listState = rememberLazyListState()
    LaunchedEffect(jumpToAutomation) {
        if (jumpToAutomation) { listState.scrollToItem(3); consumedJump() }
    }
    LazyColumn(Modifier.fillMaxSize(), state = listState, verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { Text("Settings", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
        item {
            Section("Vehicle profiles") {
                VehiclePanel(controller, state.phase, onMessage)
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
            Section("Automatic recording") {
                AutoRecordingPanel(controller, state.phase, onMessage, refreshPermissionStatus)
            }
        }
        item {
            Section("Adapter capabilities") {
                CapabilityPanel(state, report, statuses, testCapabilities, shareCapabilities, dump, detailedTest, saveDump, shareDump)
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
            Section("Warning monitoring") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Monitor available live data")
                        Text("Periodic read-only checks cover cooling, oil temperature, charging and fuel-trim patterns. Extra polling can slow live samples; CSV columns stay unchanged.", color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = s.monitorWarnings, onCheckedChange = { value -> store.update { it.copy(monitorWarnings = value) } })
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
            Section("Backup & restore") {
                Text("Export a ZIP of every vehicle and all local app data, including photos. Backups are not encrypted; keep them somewhere private.", style = MaterialTheme.typography.bodySmall)
                val offline = state.phase == Phase.DISCONNECTED
                OutlinedButton(onClick = exportBackup, enabled = offline, modifier = Modifier.fillMaxWidth()) { Text("Export full backup") }
                OutlinedButton(onClick = importBackup, enabled = offline, modifier = Modifier.fillMaxWidth()) { Text("Import full backup") }
                if (!offline) Text("Disconnect before exporting or importing.", color = Muted, style = MaterialTheme.typography.bodySmall)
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
