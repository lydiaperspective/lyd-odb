package com.lyd.odb

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/** Adapter/VIN-scoped capability history. Only a VIN hash and last six characters are stored. */
class CapabilityStore(context: Context, vehicleId: String = DEFAULT_VEHICLE_ID) {
    private val prefs = VehicleStorage(context, vehicleId).preferences("adapter_capabilities")
    private val _reports = MutableStateFlow(load())
    val reports = _reports.asStateFlow()

    private val _dump = MutableStateFlow(loadDump())
    val dump = _dump.asStateFlow()

    fun reload() { _reports.value = load(); _dump.value = loadDump() }

    fun saveDump(dump: CapabilityDump) {
        check(prefs.edit().putString("diagnostic_dump", CapabilityDumpCodec.encode(dump).toString()).commit()) { "Could not save diagnostic dump" }
        _dump.value = dump
    }

    private fun loadDump(): CapabilityDump? = runCatching {
        prefs.getString("diagnostic_dump", null)?.let { CapabilityDumpCodec.decode(JSONObject(it)) }
    }.getOrNull()

    fun lastFor(address: String?): CapabilityReport? = _reports.value.firstOrNull { it.address == address }
    fun matching(address: String, identity: VehicleIdentity?): CapabilityReport? =
        identity?.let { id -> _reports.value.firstOrNull { it.address == address && it.identity?.key == id.key } }
    fun hasIdentifiedProfile(address: String): Boolean = _reports.value.any { it.address == address && it.identity != null }

    fun save(report: CapabilityReport) {
        val updated = (listOf(report) + _reports.value.filterNot {
            it.address == report.address && it.identity?.key == report.identity?.key
        }).take(40)
        val json = JSONArray().apply { updated.forEach { put(encode(it)) } }
        check(prefs.edit().putString("reports", json.toString()).commit()) { "Could not save capability results" }
        _reports.value = updated
    }

    private fun load(): List<CapabilityReport> = runCatching {
        val a = JSONArray(prefs.getString("reports", "[]"))
        (0 until a.length()).mapNotNull { i -> runCatching { decode(a.getJSONObject(i)) }.getOrNull() }
    }.getOrDefault(emptyList())

    private fun encode(r: CapabilityReport): JSONObject = JSONObject()
        .put("address", r.address).put("vinKey", r.identity?.key ?: JSONObject.NULL)
        .put("vinSuffix", r.identity?.suffix ?: JSONObject.NULL).put("time", r.testedAt.toString())
        .put("adapterId", r.adapterId ?: JSONObject.NULL).put("description", r.adapterDescription ?: JSONObject.NULL)
        .put("protocol", r.protocol ?: JSONObject.NULL).put("protocolNumber", r.protocolNumber ?: JSONObject.NULL)
        .put("voltage", r.voltage ?: JSONObject.NULL)
        .put("signals", JSONObject().apply { r.signals.forEach { (key, value) -> put(key.name, value.name) } })
        .put("checks", JSONArray().apply { r.checks.forEach {
            put(JSONObject().put("title", it.title).put("status", it.status.name).put("detail", it.detail))
        } })

    private fun decode(o: JSONObject): CapabilityReport {
        fun str(key: String) = if (o.isNull(key)) null else o.getString(key)
        val identity = str("vinKey")?.let { key -> VehicleIdentity(key, str("vinSuffix").orEmpty()) }
        val statuses = o.getJSONObject("signals")
        val signals = Signal.entries.mapNotNull { s ->
            if (!statuses.has(s.name)) null else runCatching { s to CapabilityStatus.valueOf(statuses.getString(s.name)) }.getOrNull()
        }.toMap()
        val checks = o.getJSONArray("checks")
        return CapabilityReport(o.getString("address"), identity, Instant.parse(o.getString("time")),
            str("adapterId"), str("description"), str("protocol"), str("protocolNumber"),
            if (o.isNull("voltage")) null else o.getDouble("voltage"), signals,
            (0 until checks.length()).map { i ->
                val row = checks.getJSONObject(i)
                CapabilityCheck(row.getString("title"), CapabilityStatus.valueOf(row.getString("status")), row.getString("detail"))
            })
    }
}


object CapabilityDumpCodec {
    fun encode(dump: CapabilityDump): JSONObject = JSONObject()
        .put("started", dump.startedAt.toString()).put("finished", dump.finishedAt.toString())
        .put("detailed", dump.detailed).put("completed", dump.completed).put("summary", dump.summary)
        .put("truncated", dump.truncated).put("error", dump.error ?: JSONObject.NULL)
        .put("entries", JSONArray().apply {
            dump.entries.forEach { put(JSONObject().put("command", it.command).put("elapsed", it.elapsedMs)
                .put("response", it.response).put("failed", it.failed)) }
        })

    fun decode(o: JSONObject): CapabilityDump {
        val rows = o.getJSONArray("entries")
        require(rows.length() <= 1024)
        val entries = (0 until rows.length()).map { i ->
            val row = rows.getJSONObject(i)
            val command = row.getString("command")
            val raw = row.getString("response")
            require(command.length <= 16 && raw.length <= 8192)
            CapabilityExchange(command, row.getLong("elapsed"), if (command.equals("0902", true)) "[VIN response omitted for privacy]" else raw, row.getBoolean("failed"))
        }
        require(entries.sumOf { it.response.length } <= 384 * 1024)
        val summary = o.getString("summary")
        require(summary.length <= 32768)
        return CapabilityDump(Instant.parse(o.getString("started")), Instant.parse(o.getString("finished")),
            o.getBoolean("detailed"), o.getBoolean("completed"), entries, summary, o.getBoolean("truncated"),
            if (o.isNull("error")) null else o.getString("error"))
    }
}
