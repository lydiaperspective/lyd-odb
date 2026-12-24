package com.lyd.odb

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/** Persistent occurrences and ignored types. A disconnected or restarted app never implies recovery. */
class WarningStore(context: Context, vehicleId: String = DEFAULT_VEHICLE_ID) {
    private val prefs = VehicleStorage(context, vehicleId).preferences("vehicle_warnings")
    private val _state = MutableStateFlow(load())
    val state = _state.asStateFlow()
    init { endMonitoring() }
    fun reload() { _state.value = load(); endMonitoring() }

    fun apply(events: List<WarningEvent>) {
        if (events.isEmpty()) return
        var next = _state.value
        for (event in events) {
            when (event) {
                is WarningEvent.Detected -> if (event.record.rule !in next.ignored) {
                    next = next.copy(records = listOf(event.record) + next.records)
                }
                is WarningEvent.Recovered -> {
                    next = next.copy(records = next.records.map { r ->
                        if (r.rule == event.rule && r.endedAt == null && r.status in listOf(WarningStatus.ACTIVE, WarningStatus.DISMISSED))
                            r.copy(endedAt = event.time, status = if (r.status == WarningStatus.DISMISSED) r.status else WarningStatus.RECOVERED)
                        else r
                    })
                }
            }
        }
        save(next)
    }

    fun dismiss(id: String) {
        val old = _state.value
        save(old.copy(records = old.records.map { if (it.id == id && it.status == WarningStatus.ACTIVE) it.copy(status = WarningStatus.DISMISSED) else it }))
    }

    fun ignore(rule: WarningRule) {
        val old = _state.value
        val now = Instant.now()
        save(old.copy(ignored = old.ignored + rule, records = old.records.map {
            if (it.rule == rule && it.endedAt == null && it.status in listOf(WarningStatus.ACTIVE, WarningStatus.DISMISSED))
                it.copy(status = WarningStatus.IGNORED, endedAt = now) else it
        }))
    }

    fun unignore(rule: WarningRule) {
        val old = _state.value
        save(old.copy(ignored = old.ignored - rule))
    }

    fun endMonitoring() {
        val old = _state.value
        val now = Instant.now()
        val records = old.records.map {
            if (it.endedAt == null && it.status in listOf(WarningStatus.ACTIVE, WarningStatus.DISMISSED)) {
                it.copy(endedAt = now, status = if (it.status == WarningStatus.ACTIVE) WarningStatus.MONITOR_ENDED else it.status)
            } else it
        }
        if (records != old.records) save(old.copy(records = records))
    }

    private fun save(state: WarningState) {
        val records = state.records.filter { it.endedAt == null } + state.records.filter { it.endedAt != null }.take(200)
        val next = state.copy(records = records.sortedByDescending { it.detectedAt })
        val a = JSONArray().apply {
            next.records.forEach { r ->
                put(JSONObject().put("id", r.id).put("rule", r.rule.name).put("time", r.detectedAt.toString())
                    .put("evidence", r.evidence).put("driveLog", r.driveLog ?: JSONObject.NULL)
                    .put("status", r.status.name).put("ended", r.endedAt?.toString() ?: JSONObject.NULL))
            }
        }
        prefs.edit().putString("records", a.toString()).putStringSet("ignored", next.ignored.map { it.name }.toSet()).apply()
        _state.value = next
    }

    private fun load(): WarningState {
        val ignored = prefs.getStringSet("ignored", emptySet()).orEmpty().mapNotNull {
            runCatching { WarningRule.valueOf(it) }.getOrNull()
        }.toSet()
        val records = runCatching {
            val a = JSONArray(prefs.getString("records", "[]"))
            (0 until a.length()).mapNotNull { index ->
                runCatching {
                    val o = a.getJSONObject(index)
                    WarningRecord(o.getString("id"), WarningRule.valueOf(o.getString("rule")), Instant.parse(o.getString("time")),
                        o.getString("evidence"), if (o.isNull("driveLog")) null else o.getString("driveLog"),
                        WarningStatus.valueOf(o.getString("status")), if (o.isNull("ended")) null else Instant.parse(o.getString("ended")))
                }.getOrNull()
            }
        }.getOrDefault(emptyList())
        return WarningState(records, ignored)
    }
}
