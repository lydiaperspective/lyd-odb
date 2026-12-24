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
    val readings: Map<Signal, Reading> = emptyMap(),
    val lastUpdate: Instant? = null,
    val sweepMs: Long? = null,
    val logging: Boolean = false,
    val samples: Long = 0,
    val activeLog: String? = null
)
data class SavedLog(val name: String, val bytes: Long, val modified: Long)
data class Adapter(val name: String, val address: String)

class ObdApplication : Application() {
    lateinit var controller: ObdController
        private set
    override fun onCreate() {
        super.onCreate()
        controller = ObdController(this)
    }
}

/** Service-owned session. Main dispatcher serializes state and log lifecycle; transport runs on IO. */
class ObdController(private val context: Context) {
    val store = SettingsStore(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(ConnectionState())
    val state = _state.asStateFlow()
    private val directory = File(context.filesDir, "logs")
    private val _logs = MutableStateFlow<List<SavedLog>>(emptyList())
    val logs = _logs.asStateFlow()
    private var session: Job? = null
    private var transport: ElmTransport? = null
    private var writer: BufferedWriter? = null
    private var logSignals = emptyList<Signal>()
    init { refreshLogs() }

    @SuppressLint("MissingPermission")
    fun adapters(): List<Adapter> {
        val bluetooth = context.getSystemService(BluetoothManager::class.java)?.adapter ?: error("Bluetooth unavailable")
        check(bluetooth.isEnabled) { "Turn on Bluetooth first" }
        return bluetooth.bondedDevices.map { Adapter(it.name ?: "Bluetooth device", it.address) }.sortedBy { it.name }
    }

    @SuppressLint("MissingPermission")
    fun connect(address: String, onEnded: () -> Unit) {
        disconnect()
        _state.value = ConnectionState(Phase.CONNECTING, "Connecting to adapter…")
        val link = ElmTransport()
        transport = link
        session = scope.launch {
            try {
                val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: error("Bluetooth unavailable")
                link.connect(adapter.getRemoteDevice(address))
                _state.update { it.copy(message = "Detecting ECU protocol and available signals…") }
                val supported = link.initialize()
                _state.value = ConnectionState(Phase.CONNECTED, "Connected to vehicle", supported)
                store.update { it.copy(adapterAddress = address) }
                while (isActive) {
                    val settings = store.settings.value
                    val started = android.os.SystemClock.elapsedRealtime()
                    val recordingAtStart = writer
                    val wanted = settings.gauges.map { it.signal }.toSet() + (if (recordingAtStart != null) logSignals else emptyList())
                    val values = mutableMapOf<Signal, Reading>()
                    for (signal in ObdProtocol.requests(wanted, supported)) {
                        val raw = link.command(ObdProtocol.request(checkNotNull(signal.pid)))
                        ObdProtocol.decode(raw, signal)?.let { values[signal] = it }
                    }
                    values.putAll(ObdProtocol.derive(values))
                    val time = Instant.now()
                    val elapsed = android.os.SystemClock.elapsedRealtime() - started
                    _state.update { it.copy(readings = values.filterKeys { s -> s in wanted }, lastUpdate = time, sweepMs = elapsed) }
                    if (recordingAtStart != null && recordingAtStart === writer) appendLog(time, values)
                    delay((settings.intervalMs - elapsed).coerceAtLeast(25))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (transport === link) {
                    stopLog()
                    _state.value = ConnectionState(message = e.message ?: "Connection failed")
                }
            } finally {
                link.close()
                if (transport === link) {
                    transport = null
                    session = null
                    onEnded()
                }
            }
        }
    }

    fun disconnect() {
        val old = transport
        transport = null
        session?.cancel()
        session = null
        old?.close()
        stopLog()
        _state.value = ConnectionState()
    }

    fun startLog(): String? {
        if (state.value.phase != Phase.CONNECTED) return "Connect to the vehicle first."
        if (writer != null) return null
        val selected = store.settings.value.logged
        if (selected.isEmpty()) return "Select at least one logging signal in Settings."
        if (selected.none { ObdProtocol.available(it, state.value.supported) }) return "None of the selected log signals are reported by this ECU."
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
            _state.update { it.copy(logging = true, samples = 0, activeLog = name) }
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
        _logs.value = directory.listFiles { f -> f.isFile && f.extension == "csv" }?.map {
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
