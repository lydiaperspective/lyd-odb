package com.lyd.odb

import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.BluetoothManager
import android.content.Context
import java.io.File
import java.io.BufferedWriter
import java.time.Instant
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

enum class Phase { DISCONNECTED, CONNECTING, CONNECTED }
data class ConnectionState(
    val phase: Phase = Phase.DISCONNECTED,
    val message: String = "Connect a paired OBD-II adapter",
    val supported: Set<Int> = emptySet(),
    val adapterAddress: String? = null,
    val capabilities: Map<Signal, CapabilityStatus> = emptyMap(),
    val capabilityReport: CapabilityReport? = null,
    val capabilityMessage: String? = null,
    val capabilityTesting: Boolean = false,
    val warningLastSample: Instant? = null,
    val warningRulesEvaluated: Int = 0,
    val readings: Map<Signal, Reading> = emptyMap(),
    val lastUpdate: Instant? = null,
    val sweepMs: Long? = null,
    val logging: Boolean = false,
    val samples: Long = 0,
    val activeLog: String? = null,
    val diagnosticBusy: Boolean = false,
    val diagnosticMessage: String? = null,
    val automaticTrigger: String? = null,
    val stopOnTriggerLoss: Boolean = false,
    val autoRecordError: String? = null
)
data class SavedLog(val name: String, val bytes: Long, val modified: Long)
data class Adapter(val name: String, val address: String)

class ObdApplication : Application() {
    lateinit var controller: ObdController
        private set
    override fun onCreate() {
        super.onCreate()
        AppBackup(this).recoverPendingRestore()
        controller = ObdController(this)
    }
}

/** Service-owned session. Main dispatcher serializes state and log lifecycle; transport runs on IO. */
class ObdController(private val context: Context) {
    val vehicles = VehicleStore(context)
    private class VehicleData(context: Context, val id: String) {
        val settings = SettingsStore(context, id)
        val diagnostics = DiagnosticStore(context, id)
        val capabilities = CapabilityStore(context, id)
        val warnings = WarningStore(context, id)
        val maintenance = MaintenanceStore(context, id)
    }
    private var data = VehicleData(context, vehicles.state.value.activeId)
    val store get() = data.settings
    val diagnostics get() = data.diagnostics
    val capabilityStore get() = data.capabilities
    val warningStore get() = data.warnings
    val maintenanceStore get() = data.maintenance
    val vehicleDataVersion = MutableStateFlow(0)
    private fun loadVehicle() {
        val id = vehicles.state.value.activeId
        if (data.id != id) data = VehicleData(context, id)
        else { store.reload(); diagnostics.reload(); capabilityStore.reload(); warningStore.reload(); maintenanceStore.reload() }
        _state.value = ConnectionState()
        refreshLogs()
        vehicleDataVersion.value++
    }
    fun selectVehicle(id: String): String? {
        if (state.value.phase != Phase.DISCONNECTED || backupBusy.value) return "Disconnect before switching vehicles."
        return runCatching { vehicles.select(id); loadVehicle(); null }.getOrElse { it.message ?: "Could not switch vehicle" }
    }
    fun addVehicle(profile: VehicleProfile): String? {
        if (state.value.phase != Phase.DISCONNECTED || backupBusy.value) return "Disconnect before adding a vehicle."
        return runCatching { vehicles.add(profile); loadVehicle(); null }.getOrElse { it.message ?: "Could not add vehicle" }
    }
    fun editVehicle(profile: VehicleProfile): String? =
        runCatching { vehicles.edit(profile); null }.getOrElse { it.message ?: "Could not update vehicle" }
    val backupBusy = MutableStateFlow(false)
    val backupMessage = MutableStateFlow<String?>(null)
    fun runBackup(uri: android.net.Uri, restore: Boolean) {
        if (state.value.phase != Phase.DISCONNECTED || backupBusy.value) {
            backupMessage.value = "Disconnect from the vehicle before backing up or restoring."; return
        }
        backupBusy.value = true
        backupMessage.value = null
        val current = vehicles.state.value
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val backup = AppBackup(context)
                    if (restore) backup.restore(uri, current) else backup.export(uri, current)
                }
                if (restore) { vehicles.reload(); loadVehicle() }
                backupMessage.value = if (restore) "Backup restored successfully." else "Full backup exported successfully."
            } catch (e: Exception) {
                backupMessage.value = "Backup ${if (restore) "restore" else "export"} failed: ${e.message ?: "Unknown error"}"
            } finally {
                backupBusy.value = false
            }
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(ConnectionState())
    val state = _state.asStateFlow()
    private val directory get() = File(VehicleStorage(context, data.id).files, "logs")
    private val _logs = MutableStateFlow<List<SavedLog>>(emptyList())
    val logs = _logs.asStateFlow()
    private var session: Job? = null
    private var transport: ElmTransport? = null
    private var writer: BufferedWriter? = null
    private var logSignals = emptyList<Signal>()
    private enum class DiagnosticAction { READ, CLEAR, CAPABILITIES, DETAILED_CAPABILITIES;
        val isCapabilityTest get() = this == CAPABILITIES || this == DETAILED_CAPABILITIES
    }
    private var queuedDiagnostic: DiagnosticAction? = null
    private var warningEvaluator: WarningEvaluator? = null
    init { refreshLogs() }

    @SuppressLint("MissingPermission")
    fun adapters(): List<Adapter> {
        val bluetooth = context.getSystemService(BluetoothManager::class.java)?.adapter ?: error("Bluetooth unavailable")
        check(bluetooth.isEnabled) { "Turn on Bluetooth first" }
        return bluetooth.bondedDevices.map { Adapter(it.name ?: "Bluetooth device", it.address) }.sortedBy { it.name }
    }

    @SuppressLint("MissingPermission")
    fun connect(address: String, auto: AutoStartConfig? = null, onEnded: () -> Unit) {
        if (backupBusy.value) { onEnded(); return }
        disconnect()
        _state.value = ConnectionState(Phase.CONNECTING, "Connecting to adapter…", automaticTrigger = auto?.triggerAddress, stopOnTriggerLoss = auto?.disconnectOnTriggerLoss == true)
        val link = ElmTransport()
        transport = link
        session = scope.launch {
            try {
                val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: error("Bluetooth unavailable")
                link.connect(adapter.getRemoteDevice(address))
                _state.update { it.copy(message = "Detecting ECU protocol and available signals…") }
                val inventory = link.initialize()
                // Only reuse an old report if the connected vehicle can be positively matched.
                val saved = if (capabilityStore.hasIdentifiedProfile(address)) {
                    _state.update { it.copy(message = "Matching saved adapter/vehicle profile…") }
                    val bus = ObdBus.fromElm(link.command("ATDPN"))
                    val identity = CapabilityProbe({ cmd -> link.command(cmd) }).readIdentity(bus)
                    capabilityStore.matching(address, identity)
                } else null
                _state.value = ConnectionState(phase = Phase.CONNECTED, message = "Connected to vehicle",
                    supported = inventory.advertised, adapterAddress = address,
                    capabilities = CapabilityLogic.current(inventory, saved), capabilityReport = saved,
                    automaticTrigger = auto?.triggerAddress, stopOnTriggerLoss = auto?.disconnectOnTriggerLoss == true)
                store.update { it.copy(adapterAddress = address) }
                if (auto?.record == true) {
                    startLog()?.let { error -> _state.update { it.copy(autoRecordError = error) } }
                }
                val runner = DiagnosticRunner({ command -> link.command(command) }, diagnostics::save)
                val evaluator = WarningEvaluator()
                warningEvaluator = evaluator
                var lastWarningAt = 0L
                var monitoringPreviously = false
                var connectionScanPending = true
                var lastScannedDrive: String? = null
                var lastRecordingScan = 0L
                while (isActive) {
                    val config = store.settings.value
                    val drive = state.value.activeLog
                    val now = android.os.SystemClock.elapsedRealtime()
                    val action = queuedDiagnostic
                    queuedDiagnostic = null
                    val autoReason = when {
                        connectionScanPending && config.scanOnConnect -> ScanReason.CONNECT
                        drive != null && config.scanWhileRecording &&
                            (lastScannedDrive != drive || now - lastRecordingScan >= 60_000L) -> ScanReason.RECORDING
                        else -> null
                    }
                    connectionScanPending = false
                    if (action != null || autoReason != null) {
                        val testing = action?.isCapabilityTest == true
                        _state.update { it.copy(diagnosticBusy = true, capabilityTesting = testing,
                            diagnosticMessage = if (testing) it.diagnosticMessage else if (action == DiagnosticAction.CLEAR) "Checking preconditions and saving codes…" else "Reading fault codes…",
                            message = when (action) {
                                DiagnosticAction.CLEAR -> "Clearing codes…"
                                DiagnosticAction.CAPABILITIES, DiagnosticAction.DETAILED_CAPABILITIES -> "Testing adapter capabilities…"
                                else -> "Scanning fault codes…"
                            }, readings = emptyMap(), lastUpdate = null) }
                        if (testing) {
                            val targetStore = capabilityStore
                            val detailed = action == DiagnosticAction.DETAILED_CAPABILITIES
                            val capture = CapabilityCapture(detailed)
                            val probe = CapabilityProbe({ cmd -> capture.query(cmd) { link.command(it) } }) { progress ->
                                _state.update { it.copy(capabilityMessage = progress) }
                            }
                            var result: Pair<PidInventory, CapabilityReport>? = null
                            var interruption: String? = null
                            var dumpSaved = false
                            try {
                                result = probe.run(address, detailed)
                            } catch (e: Exception) {
                                interruption = e.javaClass.simpleName
                                throw e
                            } finally {
                                dumpSaved = runCatching { targetStore.saveDump(capture.finish(result, interruption)) }.isSuccess
                                if (!dumpSaved && transport === link) _state.update { it.copy(capabilityMessage = "Could not save diagnostic dump.") }
                            }
                            val (fresh, report) = checkNotNull(result)
                            val savedResult = runCatching { targetStore.save(report) }
                            val count = report.signals.values.count { it == CapabilityStatus.VERIFIED }
                            val unavailable = report.signals.values.count { it == CapabilityStatus.UNAVAILABLE }
                            _state.update { it.copy(supported = fresh.advertised, capabilities = report.signals, capabilityReport = report,
                                capabilityTesting = false, diagnosticBusy = false, message = "Connected to vehicle",
                                capabilityMessage = if (savedResult.isSuccess && dumpSaved) "Saved report and diagnostic dump • $count verified, $unavailable unavailable" else "Test finished, but ${if (!dumpSaved) "dump" else "report"} could not be saved.") }
                        } else {
                            val message = if (action == DiagnosticAction.CLEAR) {
                                runner.clear()
                            } else {
                                val scan = runner.scan(if (action == DiagnosticAction.READ) ScanReason.MANUAL else checkNotNull(autoReason), drive)
                                if (scan.fullyResponded) "Scan saved • ${scan.uniqueCodes} unique codes reported"
                                else "Scan saved • ${scan.uniqueCodes} codes; some responses incomplete or unavailable"
                            }
                            if (drive != null) {
                                lastScannedDrive = drive
                                lastRecordingScan = android.os.SystemClock.elapsedRealtime()
                            }
                            _state.update { it.copy(diagnosticBusy = false, diagnosticMessage = message, message = "Connected to vehicle") }
                        }
                    }
                    val settings = store.settings.value
                    val started = android.os.SystemClock.elapsedRealtime()
                    if (!settings.monitorWarnings && monitoringPreviously) {
                        evaluator.reset()
                        warningStore.endMonitoring()
                        _state.update { it.copy(warningLastSample = null, warningRulesEvaluated = 0) }
                        lastWarningAt = 0L
                    }
                    monitoringPreviously = settings.monitorWarnings
                    val warningSweep = settings.monitorWarnings && (lastWarningAt == 0L || started - lastWarningAt >= 5000L)
                    val recordingAtStart = writer
                    val normalWanted = CapabilityLogic.enabledSelection(
                        settings.gauges.map { it.signal }.toSet() + (if (recordingAtStart != null) logSignals else emptyList()),
                        state.value.capabilities)
                    // Warning sweeps periodically read all known supported live data, independently
                    // of the dashboard and CSV column selection.
                    val monitoringSignals = if (warningSweep) state.value.capabilities.filterValues {
                        it == CapabilityStatus.VERIFIED || it == CapabilityStatus.ADVERTISED
                    }.keys else emptySet()
                    val wanted = normalWanted + monitoringSignals
                    val values = mutableMapOf<Signal, Reading>()
                    for (signal in ObdProtocol.requests(wanted, CapabilityLogic.pollablePids(state.value.capabilities))) {
                        val raw = link.command(ObdProtocol.request(checkNotNull(signal.pid)))
                        ObdProtocol.decode(raw, signal)?.let { values[signal] = it }
                    }
                    values.putAll(ObdProtocol.derive(values))
                    // Fuel trim patterns require a genuine closed-loop sample. Never infer it from temperature.
                    val closedLoop = if (warningSweep && 0x03 in state.value.supported &&
                        Signal.SHORT_TRIM in values && Signal.LONG_TRIM in values) {
                        val modes = ObdProtocol.responses(link.command("0103"), 0x03, 2).map { it[0] }.filter { it != 0 }
                        if (modes.isEmpty()) null else modes.all { it == 0x02 }
                    } else null
                    val time = Instant.now()
                    val elapsed = android.os.SystemClock.elapsedRealtime() - started
                    _state.update { current ->
                        val verified = values.keys.filter { it.pid != null }.associateWith { CapabilityStatus.VERIFIED }
                        current.copy(readings = values.filterKeys { s -> s in normalWanted }, lastUpdate = time, sweepMs = elapsed,
                            capabilities = CapabilityLogic.derive(current.capabilities + verified))
                    }
                    if (recordingAtStart != null && recordingAtStart === writer) appendLog(time, values)
                    if (warningSweep && store.settings.value.monitorWarnings) {
                        val completed = android.os.SystemClock.elapsedRealtime()
                        // Overly slow sweeps are not treated as contemporaneous evidence.
                        val evaluation = evaluator.evaluate(WarningSample(time, completed,
                            if (elapsed <= 15_000L) values else emptyMap(), if (elapsed <= 15_000L) closedLoop else null,
                            state.value.activeLog), warningStore.state.value.ignored)
                        warningStore.apply(evaluation.events)
                        _state.update { it.copy(warningLastSample = time, warningRulesEvaluated = evaluation.evaluated) }
                        lastWarningAt = started
                    }
                    delay((settings.intervalMs - elapsed).coerceAtLeast(25))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (transport === link) {
                    stopLog()
                    warningStore.endMonitoring()
                    _state.value = ConnectionState(message = e.message ?: "Connection failed",
                        diagnosticMessage = if (state.value.diagnosticBusy && !state.value.capabilityTesting) "Diagnostic operation interrupted; check saved scan history." else state.value.diagnosticMessage,
                        capabilityMessage = if (state.value.capabilityTesting) "Capability test interrupted; previous capability results retained. Check the latest diagnostic dump for partial replies." else state.value.capabilityMessage)
                }
            } finally {
                link.close()
                if (transport === link) {
                    transport = null
                    session = null
                    warningEvaluator = null
                    warningStore.endMonitoring()
                    onEnded()
                }
            }
        }
    }

    fun disconnect() {
        val old = transport
        transport = null
        queuedDiagnostic = null
        warningEvaluator = null
        warningStore.endMonitoring()
        session?.cancel()
        session = null
        old?.close()
        stopLog()
        _state.value = ConnectionState()
    }

    fun dismissWarning(id: String) = warningStore.dismiss(id)
    fun ignoreWarning(rule: WarningRule) {
        warningStore.ignore(rule)
        warningEvaluator?.resetRule(rule)
    }
    fun unignoreWarning(rule: WarningRule) {
        warningStore.unignore(rule)
        warningEvaluator?.resetRule(rule)
    }

    fun requestFaultScan(): String? = queueDiagnostic(DiagnosticAction.READ)
    fun requestClearCodes(): String? = queueDiagnostic(DiagnosticAction.CLEAR)
    fun requestCapabilityTest(detailed: Boolean = false): String? = queueDiagnostic(if (detailed) DiagnosticAction.DETAILED_CAPABILITIES else DiagnosticAction.CAPABILITIES)

    private fun queueDiagnostic(action: DiagnosticAction): String? {
        val s = state.value
        if (s.phase != Phase.CONNECTED) return "Connect to the vehicle first."
        if (s.diagnosticBusy) return "A diagnostic operation is already running."
        if (action == DiagnosticAction.CLEAR && s.logging) return "Stop recording before clearing fault codes."
        if (action.isCapabilityTest && s.logging) return "Stop recording before testing capabilities."
        queuedDiagnostic = action
        _state.update {
            if (action.isCapabilityTest) it.copy(diagnosticBusy = true, capabilityTesting = true, capabilityMessage = "Capability test queued…")
            else it.copy(diagnosticBusy = true, diagnosticMessage = "Diagnostic request queued…")
        }
        return null
    }

    fun startLog(): String? {
        if (state.value.phase != Phase.CONNECTED) return "Connect to the vehicle first."
        if (writer != null) return null
        if (state.value.diagnosticBusy) return "Wait for the diagnostic operation to finish."
        val preferred = store.settings.value.logged
        if (preferred.isEmpty()) return "Select at least one logging signal in Settings."
        val selected = CapabilityLogic.enabledSelection(preferred, state.value.capabilities)
        if (selected.isEmpty()) return "None of the selected signals are available for this connection."
        return try {
            check(directory.isDirectory || directory.mkdirs()) { "Cannot create log folder" }
            val name = "drive-${System.currentTimeMillis()}.csv"
            logSignals = Signal.entries.filter { it in selected }
            val file = File(directory, name)
            val newWriter = file.bufferedWriter()
            try {
                // Each signal has a stable unit and quality field; missing data remains empty.
                newWriter.write("timestamp_utc," + logSignals.joinToString(",") { "${it.name} [${it.unit}],${it.name}_quality" })
                newWriter.newLine()
                newWriter.flush()
                writer = newWriter
            } catch (e: Exception) {
                newWriter.close()
                file.delete()
                throw e
            }
            _state.update { it.copy(logging = true, samples = 0, activeLog = name, autoRecordError = null) }
            refreshLogs()
            null
        } catch (e: Exception) {
            logSignals = emptyList()
            "Could not start log: ${e.message}"
        }
    }

    private fun appendLog(time: Instant, values: Map<Signal, Reading>) {
        try {
            val line = time.toString() + "," + logSignals.joinToString(",") { signal ->
                values[signal]?.let { String.format(Locale.US, "%.4f,%s", it.value, if (it.estimated) "estimated" else if (signal == Signal.ECONOMY) "calculated" else "measured") } ?: ","
            }
            writer?.apply { write(line); newLine(); flush() }
            _state.update { it.copy(samples = it.samples + 1) }
        } catch (e: Exception) {
            stopLog()
            _state.update { it.copy(message = "Logging stopped: ${e.message}") }
        }
    }

    fun stopLog() {
        val old = writer
        writer = null
        logSignals = emptyList()
        val error = runCatching { old?.close() }.exceptionOrNull()
        _state.update { it.copy(logging = false, activeLog = null, message = error?.let { "Log close failed: ${it.message}" } ?: it.message) }
        refreshLogs()
    }

    fun refreshLogs() {
        _logs.value = directory.listFiles { f -> f.isFile && f.extension == "csv" && f.name.startsWith("drive-") }?.map {
            SavedLog(it.name, it.length(), it.lastModified())
        }?.sortedByDescending { it.modified } ?: emptyList()
    }

    fun logFile(name: String): File? = directory.listFiles()?.firstOrNull { it.name == name && it.extension == "csv" && it.isFile }
    fun deleteLog(name: String): Boolean {
        if (name == state.value.activeLog) return false
        val deleted = logFile(name)?.delete() ?: false
        refreshLogs()
        return deleted
    }
}
