package com.lyd.odb

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class DisplayType { NUMBER, DIAL }
data class Gauge(val id: String = UUID.randomUUID().toString(), val signal: Signal, val type: DisplayType)
data class ObdSettings(
    val logged: Set<Signal> = setOf(Signal.RPM, Signal.SPEED, Signal.ECONOMY, Signal.COOLANT),
    val gauges: List<Gauge> = listOf(
        Gauge(signal = Signal.RPM, type = DisplayType.DIAL),
        Gauge(signal = Signal.SPEED, type = DisplayType.DIAL),
        Gauge(signal = Signal.ECONOMY, type = DisplayType.NUMBER),
        Gauge(signal = Signal.COOLANT, type = DisplayType.NUMBER)
    ),
    val intervalMs: Long = 1000,
    val adapterAddress: String? = null,
    val scanOnConnect: Boolean = true,
    val scanWhileRecording: Boolean = true
)
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("obd_settings", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(load())
    val settings = _settings.asStateFlow()

    private fun load(): ObdSettings {
        val defaults = ObdSettings()
        val gauges = runCatching {
            val raw = JSONArray(prefs.getString("gauges", null) ?: error("No saved layout"))
            (0 until raw.length()).mapNotNull { i ->
                runCatching {
                    val item = raw.getJSONObject(i)
                    Gauge(item.getString("id"), Signal.valueOf(item.getString("signal")), DisplayType.valueOf(item.getString("type")))
                }.getOrNull()
            }
        }.getOrDefault(defaults.gauges)
        val logged = prefs.getStringSet("logged", null)?.mapNotNull { runCatching { Signal.valueOf(it) }.getOrNull() }?.toSet() ?: defaults.logged
        return ObdSettings(logged, gauges, prefs.getLong("interval", 1000).coerceIn(250, 5000), prefs.getString("adapter", null),
            prefs.getBoolean("scan_on_connect", true), prefs.getBoolean("scan_while_recording", true))
    }

    fun update(transform: (ObdSettings) -> ObdSettings) {
        val s = transform(_settings.value)
        _settings.value = s
        val gauges = JSONArray()
        s.gauges.forEach { gauges.put(JSONObject().put("id", it.id).put("signal", it.signal.name).put("type", it.type.name)) }
        prefs.edit().putString("gauges", gauges.toString()).putStringSet("logged", s.logged.map { it.name }.toSet())
            .putLong("interval", s.intervalMs).putString("adapter", s.adapterAddress)
            .putBoolean("scan_on_connect", s.scanOnConnect).putBoolean("scan_while_recording", s.scanWhileRecording).apply()
    }
}
