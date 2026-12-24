package com.lyd.odb

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

private fun defaultGauges() = listOf(
    Gauge(signal = Signal.RPM, type = DisplayType.DIAL),
    Gauge(signal = Signal.SPEED, type = DisplayType.DIAL),
    Gauge(signal = Signal.ECONOMY, type = DisplayType.NUMBER),
    Gauge(signal = Signal.COOLANT, type = DisplayType.NUMBER)
)
data class ObdSettings(
    val logged: Set<Signal> = setOf(Signal.RPM, Signal.SPEED, Signal.ECONOMY, Signal.COOLANT),
    val dashboards: DashboardLayouts = DashboardLayouts.migrate(defaultGauges()),
    val intervalMs: Long = 1000,
    val adapterAddress: String? = null,
    val scanOnConnect: Boolean = true,
    val scanWhileRecording: Boolean = true,
    val monitorWarnings: Boolean = true
) {
    // Poll the active profile's pages, so swiping need not wait for a new polling sweep.
    val gauges: List<Gauge> get() = dashboards.active.pages.flatMap { it.gauges }
}
class SettingsStore(context: Context, vehicleId: String = DEFAULT_VEHICLE_ID) {
    private val prefs = VehicleStorage(context, vehicleId).preferences("obd_settings")
    private val _settings = MutableStateFlow(load())
    val settings = _settings.asStateFlow()

    fun reload() { _settings.value = load() }

    private fun decodeGauges(raw: JSONArray): List<Gauge> = (0 until raw.length()).mapNotNull { i ->
        runCatching {
            val item = raw.getJSONObject(i)
            Gauge(item.getString("id"), Signal.valueOf(item.getString("signal")), DisplayType.valueOf(item.getString("type")))
        }.getOrNull()
    }
    private fun encodeGauges(gauges: List<Gauge>) = JSONArray().apply {
        gauges.forEach { put(JSONObject().put("id", it.id).put("signal", it.signal.name).put("type", it.type.name)) }
    }
    private fun load(): ObdSettings {
        val defaults = ObdSettings()
        val dashboards = runCatching {
            val raw = JSONArray(prefs.getString("dashboard_profiles", null) ?: error("No profiles"))
            val profiles = (0 until raw.length()).mapNotNull { i ->
                runCatching {
                    val p = raw.getJSONObject(i)
                    val a = p.getJSONArray("pages")
                    val pages = (0 until a.length()).mapNotNull { j ->
                        runCatching {
                            val page = a.getJSONObject(j)
                            DashboardPage(page.getString("id"), page.getString("name"), decodeGauges(page.getJSONArray("gauges")))
                        }.getOrNull()
                    }
                    require(pages.isNotEmpty())
                    DashboardProfile(p.getString("id"), p.getString("name"), pages)
                }.getOrNull()
            }
            require(profiles.isNotEmpty())
            DashboardLayouts(profiles, prefs.getString("active_dashboard", null) ?: profiles.first().id)
        }.getOrElse {
            val old = runCatching { decodeGauges(JSONArray(prefs.getString("gauges", null) ?: error("No saved layout"))) }
                .getOrDefault(defaults.gauges)
            DashboardLayouts.migrate(old)
        }
        val logged = prefs.getStringSet("logged", null)?.mapNotNull { runCatching { Signal.valueOf(it) }.getOrNull() }?.toSet() ?: defaults.logged
        return ObdSettings(logged, dashboards, prefs.getLong("interval", 1000).coerceIn(250, 5000), prefs.getString("adapter", null),
            prefs.getBoolean("scan_on_connect", true), prefs.getBoolean("scan_while_recording", true),
            prefs.getBoolean("monitor_warnings", true))
    }

    fun update(transform: (ObdSettings) -> ObdSettings) {
        val s = transform(_settings.value)
        val profiles = JSONArray().apply {
            s.dashboards.profiles.forEach { p ->
                val pages = JSONArray().apply {
                    p.pages.forEach { page ->
                        put(JSONObject().put("id", page.id).put("name", page.name).put("gauges", encodeGauges(page.gauges)))
                    }
                }
                put(JSONObject().put("id", p.id).put("name", p.name).put("pages", pages))
            }
        }
        prefs.edit().putString("dashboard_profiles", profiles.toString()).putString("active_dashboard", s.dashboards.active.id)
            .putStringSet("logged", s.logged.map { it.name }.toSet())
            .putLong("interval", s.intervalMs).putString("adapter", s.adapterAddress)
            .putBoolean("scan_on_connect", s.scanOnConnect).putBoolean("scan_while_recording", s.scanWhileRecording)
            .putBoolean("monitor_warnings", s.monitorWarnings).apply()
        _settings.value = s
    }
    fun updateDashboards(transform: (DashboardLayouts) -> DashboardLayouts) = update { it.copy(dashboards = transform(it.dashboards)) }
}
