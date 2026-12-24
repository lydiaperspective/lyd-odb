package com.lyd.odb

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Private, atomic scan snapshots survive app restarts; exported CSVs are generated on demand. */
class DiagnosticStore(context: Context, vehicleId: String = DEFAULT_VEHICLE_ID) {
    private val root = File(VehicleStorage(context, vehicleId).files, "diagnostics")
    private val exportDir = File(VehicleStorage(context, vehicleId).files, "logs")
    private val _scans = MutableStateFlow<List<DiagnosticScan>>(emptyList())
    val scans = _scans.asStateFlow()
    init { reload() }
    fun reload() {
        _scans.value = root.listFiles { f -> f.isFile && f.extension == "json" }
            ?.mapNotNull { runCatching { fromJson(JSONObject(AtomicFile(it).readFully().toString(Charsets.UTF_8))) }.getOrNull() }
            ?.sortedByDescending { it.time }.orEmpty()
    }

    fun save(scan: DiagnosticScan) {
        check(root.isDirectory || root.mkdirs()) { "Cannot create diagnostic history folder" }
        val file = AtomicFile(File(root, "${scan.id}.json"))
        val stream = file.startWrite()
        try {
            stream.write(toJson(scan).toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
        _scans.value = (_scans.value.filterNot { it.id == scan.id } + scan).sortedByDescending { it.time }
    }

    fun delete(id: String): Boolean {
        val scan = _scans.value.firstOrNull { it.id == id } ?: return false
        val file = File(root, "${scan.id}.json")
        AtomicFile(file).delete()
        if (file.exists()) return false
        File(exportDir, "faults-${scan.id}.csv").delete()
        _scans.value = _scans.value.filterNot { it.id == id }
        return true
    }

    fun export(scan: DiagnosticScan): String {
        check(exportDir.isDirectory || exportDir.mkdirs()) { "Cannot create export folder" }
        val name = "faults-${scan.id}.csv"
        writeCsv(File(exportDir, name), listOf(scan))
        return name
    }

    fun exportAll(): String {
        check(exportDir.isDirectory || exportDir.mkdirs()) { "Cannot create export folder" }
        val name = "faults-history-${System.currentTimeMillis()}.csv"
        writeCsv(File(exportDir, name), _scans.value)
        return name
    }

    private fun writeCsv(file: File, scans: List<DiagnosticScan>) {
        file.bufferedWriter().use { out ->
            out.appendLine("timestamp_utc,scan_id,reason,drive_log,protocol,mil_on,reported_stored_count,category,status,ecu,code,description,clear_outcome,raw_response")
            for (scan in scans) for (result in scan.results) {
                val codes: List<Fault?> = if (result.codes.isEmpty()) listOf(null) else result.codes
                for (fault in codes) {
                    val columns = listOf(scan.time.toString(), scan.id, scan.reason.name, scan.driveLog.orEmpty(),
                        scan.bus.name, scan.milOn?.toString().orEmpty(), scan.reportedCount?.toString().orEmpty(),
                        result.category.name, result.status.name, fault?.ecu.orEmpty(), fault?.code.orEmpty(),
                        fault?.code?.let(FaultDecoder::description).orEmpty(), scan.clearOutcome.orEmpty(), result.raw)
                    out.appendLine(columns.joinToString(",") { csv(it) })
                }
            }
        }
    }

    private fun csv(s: String): String {
        val safe = if (s.firstOrNull() in listOf('=', '+', '-', '@', '\t', '\r')) "'$s" else s
        return "\"" + safe.replace("\"", "\"\"") + "\""
    }

    private fun toJson(s: DiagnosticScan) = JSONObject()
        .put("id", s.id).put("time", s.time.toString()).put("reason", s.reason.name)
        .put("driveLog", s.driveLog ?: JSONObject.NULL).put("bus", s.bus.name)
        .put("milOn", s.milOn ?: JSONObject.NULL).put("reportedCount", s.reportedCount ?: JSONObject.NULL)
        .put("clearOutcome", s.clearOutcome ?: JSONObject.NULL)
        .put("results", JSONArray().apply {
            s.results.forEach { r ->
                put(JSONObject().put("category", r.category.name).put("status", r.status.name).put("raw", r.raw)
                    .put("codes", JSONArray().apply {
                        r.codes.forEach { c -> put(JSONObject().put("code", c.code).put("ecu", c.ecu ?: JSONObject.NULL)) }
                    }))
            }
        })
    internal fun fromJson(o: JSONObject): DiagnosticScan {
        val rows = o.getJSONArray("results")
        val results = (0 until rows.length()).map { i ->
            val row = rows.getJSONObject(i)
            val codes = row.getJSONArray("codes")
            FaultResult(FaultCategory.valueOf(row.getString("category")), FaultStatus.valueOf(row.getString("status")),
                (0 until codes.length()).map { j ->
                    val c = codes.getJSONObject(j)
                    Fault(c.getString("code"), if (c.isNull("ecu")) null else c.getString("ecu"))
                }, row.optString("raw"))
        }
        return DiagnosticScan(o.getString("id"), Instant.parse(o.getString("time")), ScanReason.valueOf(o.getString("reason")),
            if (o.isNull("driveLog")) null else o.getString("driveLog"), ObdBus.valueOf(o.getString("bus")),
            if (o.isNull("milOn")) null else o.getBoolean("milOn"),
            if (o.isNull("reportedCount")) null else o.getInt("reportedCount"), results,
            if (o.isNull("clearOutcome")) null else o.getString("clearOutcome"))
    }
}
