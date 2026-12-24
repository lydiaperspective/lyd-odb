package com.lyd.odb

import java.time.Instant
import java.util.Locale
import java.util.UUID

enum class ObdBus(val headerLength: Int) {
    CAN_11(3), CAN_29(8), LEGACY(0), UNKNOWN(0);
    val isCan get() = this == CAN_11 || this == CAN_29

    companion object {
        fun fromElm(raw: String): ObdBus {
            val protocol = raw.trim().uppercase(Locale.US).removePrefix("A").toIntOrNull(16) ?: return UNKNOWN
            return when (protocol) {
                6, 8 -> CAN_11
                7, 9 -> CAN_29
                in 1..5 -> LEGACY
                else -> UNKNOWN
            }
        }
    }
}
enum class FaultCategory(val label: String, val request: String, val response: Int) {
    STORED("Stored / confirmed", "03", 0x43),
    PENDING("Pending", "07", 0x47),
    PERMANENT("Permanent", "0A", 0x4A);
}
enum class FaultStatus(val label: String) {
    COMPLETE("Response received"), NO_RESPONSE("No ECU response"),
    PARTIAL("Incomplete response"), ERROR("Unrecognized or rejected response"), NOT_RUN("Not scanned")
}
data class Fault(val code: String, val ecu: String? = null)
data class FaultResult(val category: FaultCategory, val status: FaultStatus, val codes: List<Fault> = emptyList(), val raw: String = "")
enum class ScanReason(val label: String) {
    MANUAL("Manual scan"), CONNECT("On connection"), RECORDING("During recording"), BEFORE_CLEAR("Before clearing"), AFTER_CLEAR("After clearing")
}
data class DiagnosticScan(
    val id: String = UUID.randomUUID().toString(),
    val time: Instant = Instant.now(),
    val reason: ScanReason,
    val driveLog: String?,
    val bus: ObdBus = ObdBus.UNKNOWN,
    val milOn: Boolean? = null,
    val reportedCount: Int? = null,
    val results: List<FaultResult> = FaultCategory.entries.map { FaultResult(it, FaultStatus.NOT_RUN) },
    val clearOutcome: String? = null
) {
    val uniqueCodes: Int get() = results.flatMap { it.codes }.map { it.code }.distinct().size
    val fullyResponded: Boolean get() = results.all { it.status == FaultStatus.COMPLETE }
}
data class MonitorStatus(val milOn: Boolean?, val reportedCount: Int?)

object FaultDecoder {
    private val hex = Regex("^[0-9A-F]+$")
    private data class Message(val data: List<Int>, val ecu: String?)
    private data class Frames(val length: Int, val data: MutableList<Int>, var next: Int = 1)
    private data class Assembly(val messages: List<Message>, val incomplete: Boolean, val noData: Boolean)

    fun code(a: Int, b: Int): String = String.format(Locale.US, "%c%d%X%02X",
        "PCBU"[(a shr 6) and 3], (a shr 4) and 3, a and 15, b)

    fun monitor(raw: String): MonitorStatus {
        val replies = ObdProtocol.responses(raw, 0x01, 4)
        if (replies.isEmpty()) return MonitorStatus(null, null)
        return MonitorStatus(replies.any { it[0] and 0x80 != 0 }, replies.sumOf { it[0] and 0x7F })
    }

    fun safeToClear(rpmRaw: String, speedRaw: String): Boolean {
        val rpm = ObdProtocol.responses(rpmRaw, 0x0C, 2)
        val speed = ObdProtocol.responses(speedRaw, 0x0D, 1)
        return rpm.isNotEmpty() && speed.isNotEmpty() &&
            rpm.all { it[0] == 0 && it[1] == 0 } && speed.all { it[0] == 0 }
    }

    fun decode(raw: String, bus: ObdBus, category: FaultCategory): FaultResult {
        if (bus == ObdBus.UNKNOWN) return FaultResult(category, FaultStatus.ERROR, raw = raw.take(4096))
        val parsed = assemble(raw, bus, category.request)
        var bad = parsed.incomplete
        var valid = false
        val faults = linkedSetOf<Fault>()
        for (message in parsed.messages) {
            val bytes = message.data
            if (bytes.firstOrNull() != category.response) {
                bad = true
                continue
            }
            val pairs: List<Int>
            if (bus.isCan) {
                val count = bytes.getOrNull(1)
                if (count == null || bytes.size < 2 + count * 2) { bad = true; continue }
                pairs = bytes.subList(2, 2 + count * 2)
                // A count of zero is a real empty response. Reject zero-padded pairs inside a nonzero count.
                if (pairs.chunked(2).any { it[0] == 0 && it[1] == 0 }) { bad = true; continue }
            } else {
                pairs = bytes.drop(1)
                if (pairs.size % 2 != 0 || pairs.isEmpty()) { bad = true; continue }
            }
            valid = true
            pairs.chunked(2).filterNot { it[0] == 0 && it[1] == 0 }.forEach {
                faults += Fault(code(it[0], it[1]), message.ecu)
            }
        }
        val status = when {
            valid && (bad || parsed.noData) -> FaultStatus.PARTIAL
            valid -> FaultStatus.COMPLETE
            parsed.noData && !bad -> FaultStatus.NO_RESPONSE
            else -> FaultStatus.ERROR
        }
        return FaultResult(category, status, faults.toList(), raw.take(4096))
    }

    /** Detect a valid application payload for purely read-only capability checks. */
    fun hasPayload(raw: String, bus: ObdBus, request: String, prefix: List<Int>, minimum: Int): Boolean =
        bus != ObdBus.UNKNOWN && assemble(raw, bus, request).messages.any {
            it.data.size >= minimum && it.data.take(prefix.size) == prefix
        }

    /** Union valid four-byte support bitmaps across all responding ECUs. */
    fun supportBitmap(raw: String, bus: ObdBus, request: String, prefix: List<Int>, base: Int): Set<Int> =
        assemble(raw, bus, request).messages.filter {
            it.data.size >= prefix.size + 4 && it.data.take(prefix.size) == prefix
        }.flatMap { message ->
            val mask = message.data.drop(prefix.size)
            (1..32).filter { offset -> mask[(offset - 1) / 8] and (0x80 shr ((offset - 1) % 8)) != 0 }
                .map { base + it }
        }.toSet()

    fun hasHeaderedPayload(raw: String, bus: ObdBus, request: String, prefix: List<Int>, minimum: Int): Boolean =
        bus.isCan && assemble(raw, bus, request).messages.any {
            it.ecu != null && it.data.size >= minimum && it.data.take(prefix.size) == prefix
        }

    /** Require a complete, unambiguous 17-character VIN, never an invented match. */
    fun vehicleVin(raw: String, bus: ObdBus): String? {
        if (bus == ObdBus.UNKNOWN) return null
        val parsed = assemble(raw, bus, "0902")
        if (parsed.incomplete || parsed.noData) return null
        val payloads = parsed.messages.map { it.data }
        val vin = if (bus.isCan) {
            val candidates = payloads.mapNotNull { data ->
                if (data.size < 20 || data.take(3) != listOf(0x49, 0x02, 0x01)) null
                else data.subList(3, 20).map { it.toChar() }.joinToString("")
            }.distinct()
            if (candidates.size != 1 || payloads.any { it.size < 20 || it.take(3) != listOf(0x49, 0x02, 0x01) }) return null
            candidates.single()
        } else {
            val parts = payloads.filter { it.size >= 7 && it.take(2) == listOf(0x49, 0x02) }
            if (parts.size != 5 || parts.map { it[2] }.sorted() != (1..5).toList()) return null
            parts.sortedBy { it[2] }.flatMap { it.subList(3, 7) }.dropWhile { it == 0 }
                .map { it.toChar() }.joinToString("")
        }
        return vin.takeIf { it.matches(Regex("[A-HJ-NPR-Z0-9]{17}")) }
    }

    /** Require positive acknowledgement; a missing or negative response is never success. */
    fun clearAcknowledged(raw: String, bus: ObdBus): Boolean {
        val parsed = assemble(raw, bus, "04")
        return !parsed.incomplete && !parsed.noData && parsed.messages.isNotEmpty() && parsed.messages.all {
            it.data.firstOrNull() == 0x44
        }
    }

    /** Handle standard ELM headerless replies, CAN ISO-TP headers, and numbered headerless messages.
     * Interleaved/ambiguous headerless multi-frame messages are rejected instead of making up codes. */
    private fun assemble(raw: String, bus: ObdBus, request: String): Assembly {
        val messages = mutableListOf<Message>()
        val perEcu = mutableMapOf<String, Frames>()
        var numbered: Frames? = null
        var numberedInvalid = false
        var bad = false
        var noData = false
        fun bytes(s: String): List<Int>? {
            if (s.isEmpty() || s.length % 2 != 0 || !hex.matches(s)) return null
            return s.chunked(2).map { it.toInt(16) }
        }
        fun completeNumbered() {
            val f = numbered ?: return
            if (!numberedInvalid && f.data.size >= f.length) messages += Message(f.data.take(f.length), null)
            else bad = true
            numbered = null
            numberedInvalid = false
        }
        val response = (request.take(2).toInt(16) + 0x40)
        for (line in raw.uppercase(Locale.US).split(Regex("[\\r\\n>]+"))) {
            val s = line.trim().replace(Regex("\\s+"), "")
            if (s.isEmpty() || s == request || s == "SEARCHING..." || s == "BUSINIT:OK") continue
            if (s == "NODATA") { noData = true; continue }
            if (bus.isCan && s.length == 3 && hex.matches(s)) {
                // ELM prints the total payload length in hex, then 0:, 1:, ... segments.
                if (numbered != null) {
                    if (numbered!!.data.size < numbered!!.length) {
                        // Multiple headerless responses have become entangled; don't trust either.
                        numberedInvalid = true
                        bad = true
                    } else completeNumbered()
                }
                if (numberedInvalid) continue
                val len = s.toInt(16)
                if (len !in 1..4095) { bad = true; continue }
                numbered = Frames(len, mutableListOf(), 0)
                continue
            }
            if (bus.isCan && ':' in s) {
                val parts = s.split(':', limit = 2)
                val index = parts[0].toIntOrNull(16)
                val data = bytes(parts[1])
                val f = numbered
                if (numberedInvalid || f == null || index != f.next || data == null) {
                    bad = true
                    numberedInvalid = true
                    continue
                }
                f.data.addAll(data)
                f.next = (f.next + 1) and 15
                if (f.data.size >= f.length) completeNumbered()
                continue
            }
            if (numbered != null) { bad = true; numberedInvalid = true }
            val direct = bytes(s)
            if (direct != null && (direct.first() == response || direct.first() == 0x7F)) {
                messages += Message(direct, null)
                continue
            }
            if (!bus.isCan || s.length <= bus.headerLength || !hex.matches(s)) { bad = true; continue }
            val ecu = s.take(bus.headerLength)
            val frame = bytes(s.drop(bus.headerLength))
            if (frame.isNullOrEmpty()) { bad = true; continue }
            val pci = frame[0]
            when (pci shr 4) {
                0 -> {
                    val len = pci and 15
                    if (len !in 1..7 || frame.size < 1 + len) bad = true
                    else messages += Message(frame.drop(1).take(len), ecu)
                }
                1 -> {
                    val len = if (frame.size < 2) 0 else ((pci and 15) shl 8) + frame[1]
                    if (len !in 8..4095 || frame.size < 3) { bad = true; continue }
                    if (perEcu.containsKey(ecu)) bad = true
                    perEcu[ecu] = Frames(len, frame.drop(2).toMutableList())
                }
                2 -> {
                    val f = perEcu[ecu]
                    if (f == null || (pci and 15) != f.next || frame.size < 2) {
                        bad = true
                        perEcu.remove(ecu)
                        continue
                    }
                    f.data.addAll(frame.drop(1))
                    f.next = (f.next + 1) and 15
                    if (f.data.size >= f.length) {
                        messages += Message(f.data.take(f.length), ecu)
                        perEcu.remove(ecu)
                    }
                }
                else -> bad = true
            }
        }
        if (numbered != null) completeNumbered()
        if (perEcu.isNotEmpty()) bad = true
        if (messages.isEmpty() && !noData) bad = true
        return Assembly(messages, bad, noData)
    }

    /** A small offline index of common generic codes. Never guess OEM-specific meanings. */
    fun description(code: String): String? = descriptions[code]
    private val descriptions = mapOf(
        "P0100" to "Mass or volume airflow circuit fault",
        "P0101" to "Mass or volume airflow range/performance",
        "P0113" to "Intake air temperature sensor circuit high",
        "P0128" to "Coolant temperature below thermostat regulating temperature",
        "P0130" to "Oxygen sensor circuit fault (bank 1, sensor 1)",
        "P0133" to "Oxygen sensor circuit slow response (bank 1, sensor 1)",
        "P0171" to "System too lean (bank 1)",
        "P0172" to "System too rich (bank 1)",
        "P0300" to "Random or multiple cylinder misfire detected",
        "P0301" to "Cylinder 1 misfire detected",
        "P0302" to "Cylinder 2 misfire detected",
        "P0303" to "Cylinder 3 misfire detected",
        "P0304" to "Cylinder 4 misfire detected",
        "P0325" to "Knock sensor 1 circuit fault",
        "P0335" to "Crankshaft position sensor A circuit fault",
        "P0340" to "Camshaft position sensor A circuit fault",
        "P0401" to "Exhaust gas recirculation flow insufficient",
        "P0420" to "Catalyst system efficiency below threshold (bank 1)",
        "P0440" to "Evaporative emission system fault",
        "P0441" to "Evaporative emission system incorrect purge flow",
        "P0442" to "Evaporative emission system small leak detected",
        "P0455" to "Evaporative emission system large leak detected",
        "P0456" to "Evaporative emission system very small leak detected",
        "P0500" to "Vehicle speed sensor fault",
        "P0562" to "System voltage low",
        "U0100" to "Lost communication with ECM/PCM A"
    )
}
