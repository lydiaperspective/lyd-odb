package com.lyd.odb

import java.security.MessageDigest
import java.time.Instant
import java.util.Locale

enum class CapabilityStatus(val label: String) {
    VERIFIED("Verified"),
    ADVERTISED("Advertised; sample not verified"),
    UNAVAILABLE("Not supported"),
    UNKNOWN("Inconclusive / not verified")
}

data class PidInventory(val advertised: Set<Int>, val covered: Set<Int>) {
    fun status(pid: Int): CapabilityStatus = when {
        pid in advertised -> CapabilityStatus.ADVERTISED
        pid in covered -> CapabilityStatus.UNAVAILABLE
        else -> CapabilityStatus.UNKNOWN
    }

    companion object {
        suspend fun discover(maxBase: Int = 0x60, command: suspend (Int) -> String): PidInventory {
            val advertised = mutableSetOf<Int>()
            val covered = mutableSetOf<Int>()
            for (base in 0..maxBase step 0x20) {
                val raw = command(base)
                if (ObdProtocol.responses(raw, base, 4).isEmpty()) {
                    // A missing continuation page is not evidence that its PIDs are unsupported.
                    if (base == 0) throw java.io.IOException("No OBD-II ECU response. Check ignition and adapter.")
                    break
                }
                covered.addAll((base + 1)..minOf(0xFF, base + 32))
                val page = ObdProtocol.supported(raw, base)
                advertised.addAll(page.filter { it <= 0xFF })
                if (base + 32 !in page) {
                    // ECU(s) explicitly report no further PID group.
                    covered.addAll((base + 33)..minOf(0xFF, maxBase + 32))
                    break
                }
            }
            return PidInventory(advertised, covered)
        }
    }
}

data class VehicleIdentity(val key: String, val suffix: String) {
    companion object {
        fun fromVin(vin: String): VehicleIdentity {
            val key = MessageDigest.getInstance("SHA-256").digest(vin.toByteArray(Charsets.US_ASCII))
                .joinToString("") { "%02x".format(Locale.US, it.toInt() and 0xFF) }
            return VehicleIdentity(key, vin.takeLast(6))
        }
    }
}
data class CapabilityCheck(val title: String, val status: CapabilityStatus, val detail: String)
data class CapabilityReport(
    val address: String,
    val identity: VehicleIdentity?,
    val testedAt: Instant = Instant.now(),
    val adapterId: String?,
    val adapterDescription: String?,
    val protocol: String?,
    val protocolNumber: String?,
    val voltage: Double?,
    val signals: Map<Signal, CapabilityStatus>,
    val checks: List<CapabilityCheck>
)

object CapabilityLogic {
    val direct = Signal.entries.filter { it.pid != null }

    /** Successful samples win even if an ECU incorrectly omits the PID from its bitmap. */
    fun afterProbe(inventory: PidInventory, successful: Set<Signal>): Map<Signal, CapabilityStatus> =
        derive(direct.associateWith { signal ->
            if (signal in successful) CapabilityStatus.VERIFIED else inventory.status(checkNotNull(signal.pid))
        })

    /** Reuse only a matching adapter/VIN report and give fresh advertised support priority over old negatives. */
    fun current(inventory: PidInventory, saved: CapabilityReport? = null): Map<Signal, CapabilityStatus> =
        derive(direct.associateWith { signal ->
            val fresh = inventory.status(checkNotNull(signal.pid))
            val previous = saved?.signals?.get(signal)
            when {
                previous == CapabilityStatus.VERIFIED -> CapabilityStatus.VERIFIED
                fresh == CapabilityStatus.ADVERTISED -> fresh
                fresh == CapabilityStatus.UNAVAILABLE -> fresh
                previous == CapabilityStatus.UNAVAILABLE -> previous
                else -> fresh
            }
        })

    private fun or(a: CapabilityStatus, b: CapabilityStatus): CapabilityStatus = when {
        a == CapabilityStatus.VERIFIED || b == CapabilityStatus.VERIFIED -> CapabilityStatus.VERIFIED
        a == CapabilityStatus.ADVERTISED || b == CapabilityStatus.ADVERTISED -> CapabilityStatus.ADVERTISED
        a == CapabilityStatus.UNAVAILABLE && b == CapabilityStatus.UNAVAILABLE -> CapabilityStatus.UNAVAILABLE
        else -> CapabilityStatus.UNKNOWN
    }
    private fun and(a: CapabilityStatus, b: CapabilityStatus): CapabilityStatus = when {
        a == CapabilityStatus.UNAVAILABLE || b == CapabilityStatus.UNAVAILABLE -> CapabilityStatus.UNAVAILABLE
        a == CapabilityStatus.UNKNOWN || b == CapabilityStatus.UNKNOWN -> CapabilityStatus.UNKNOWN
        a == CapabilityStatus.VERIFIED && b == CapabilityStatus.VERIFIED -> CapabilityStatus.VERIFIED
        else -> CapabilityStatus.ADVERTISED
    }
    fun derive(base: Map<Signal, CapabilityStatus>): Map<Signal, CapabilityStatus> {
        fun status(signal: Signal) = base[signal] ?: CapabilityStatus.UNKNOWN
        val fuel = or(status(Signal.ECU_FUEL_RATE), status(Signal.MAF))
        return base + (Signal.FUEL_RATE to fuel) + (Signal.ECONOMY to and(fuel, status(Signal.SPEED)))
    }

    fun verifiedDashboardSignals(statuses: Map<Signal, CapabilityStatus>): List<Signal> =
        Signal.entries.filter { statuses[it] == CapabilityStatus.VERIFIED }

    fun enabledSelection(preferred: Set<Signal>, statuses: Map<Signal, CapabilityStatus>): Set<Signal> =
        preferred.filterNot { statuses[it] == CapabilityStatus.UNAVAILABLE }.toSet()

    /** Unknown-but-selected data can still be attempted; only confirmed negatives are excluded. */
    fun pollablePids(statuses: Map<Signal, CapabilityStatus>): Set<Int> = direct
        .filterNot { statuses[it] == CapabilityStatus.UNAVAILABLE }.mapNotNull { it.pid }.toSet()

    fun actualSupportCount(statuses: Map<Signal, CapabilityStatus>) =
        statuses.values.count { it == CapabilityStatus.VERIFIED || it == CapabilityStatus.ADVERTISED }
}

/** Allow-listed read-only capability queries only. Never sends a clear, actuator, or programming command. */
class CapabilityProbe(private val command: suspend (String) -> String, private val progress: (String) -> Unit = {}) {
    private fun textReply(raw: String): String? = raw.trim().take(120).takeIf {
        it.isNotBlank() && it != "?" && !it.contains("ERROR", true) && !it.contains("NO DATA", true) && !it.contains("STOPPED", true) && !it.contains("UNABLE", true)
    }

    suspend fun readIdentity(bus: ObdBus): VehicleIdentity? {
        if (bus == ObdBus.UNKNOWN) return null
        return FaultDecoder.vehicleVin(command("0902"), bus)?.let { VehicleIdentity.fromVin(it) }
    }

    /** Follow only advertised standardized bitmap pages; never sweep unknown service IDs. */
    private suspend fun readAdvertised(response: Int, service: String, bus: ObdBus, first: String, frame: Boolean = false): List<Int> {
        if (bus == ObdBus.UNKNOWN) return emptyList()
        val supported = mutableSetOf<Int>()
        var raw = first
        for (base in 0..0xE0 step 0x20) {
            val request = service + "%02X".format(Locale.US, base) + if (frame) "00" else ""
            if (base != 0) raw = command(request)
            val prefix = listOf(response, base) + if (frame) listOf(0) else emptyList()
            val page = FaultDecoder.supportBitmap(raw, bus, request, prefix, base)
            supported += page
            if (base + 32 !in page) break
        }
        return supported.filter { it in 1..255 && it % 32 != 0 }.sorted()
    }

    suspend fun run(address: String, detailed: Boolean = false): Pair<PidInventory, CapabilityReport> {
        progress("Reading adapter identification")
        val adapterId = textReply(command("ATI"))
        val description = textReply(command("AT@1"))
        val protocol = textReply(command("ATDP"))
        val protocolRaw = command("ATDPN")
        val protocolNumber = textReply(protocolRaw)
        val bus = ObdBus.fromElm(protocolRaw)
        val voltage = Regex("^([0-9]+(?:\\.[0-9]+)?)\\s*V$", RegexOption.IGNORE_CASE)
            .matchEntire(command("ATRV").trim())?.groupValues?.get(1)?.toDoubleOrNull()
        progress("Reading ECU supported-PID lists")
        val inventory = PidInventory.discover(if (detailed) 0xE0 else 0x60) { command(ObdProtocol.request(it)) }
        val successful = mutableSetOf<Signal>()
        for ((index, signal) in CapabilityLogic.direct.withIndex()) {
            progress("Testing ${index + 1}/${CapabilityLogic.direct.size}: ${signal.title}")
            val raw = command(ObdProtocol.request(checkNotNull(signal.pid)))
            if (ObdProtocol.decode(raw, signal) != null) successful.add(signal)
        }
        if (detailed) {
            val known = CapabilityLogic.direct.mapNotNull { it.pid }.toSet()
            val extra = inventory.advertised.filter { it in 1..255 && it % 32 != 0 && it !in known }.sorted()
            extra.forEachIndexed { index, pid ->
                progress("Sampling additional live data ${index + 1}/${extra.size}")
                command(ObdProtocol.request(pid))
            }
        }
        progress("Checking diagnostic services")
        val checks = mutableListOf<CapabilityCheck>()
        fun result(title: String, ok: Boolean, yes: String = "Valid response", no: String = "No valid response; may depend on current ECU state") =
            CapabilityCheck(title, if (ok) CapabilityStatus.VERIFIED else CapabilityStatus.UNKNOWN, if (ok) yes else no)

        val monitor = FaultDecoder.monitor(command("0101"))
        checks += result("MIL / readiness status (01)", monitor.milOn != null)
        for (category in FaultCategory.entries) {
            val reply = command(category.request)
            val decoded = FaultDecoder.decode(reply, bus, category)
            checks += result("${category.label} codes (${category.request})",
                decoded.status == FaultStatus.COMPLETE || decoded.codes.isNotEmpty(),
                "ECU replies to service", "No complete response; support not confirmed")
        }
        // Freeze-frame may not exist; no response is deliberately inconclusive.
        val freeze = command("020000")
        checks += result("Freeze-frame support (02)", FaultDecoder.hasPayload(freeze, bus, "02", listOf(0x42, 0x00, 0x00), 7))
        if (detailed) {
            val frozen = readAdvertised(0x42, "02", bus, freeze, frame = true)
            frozen.forEachIndexed { index, pid ->
                progress("Reading freeze-frame data ${index + 1}/${frozen.size}")
                command("02%02X00".format(Locale.US, pid))
            }
        }
        if (bus.isCan) {
            val monitors = command("0600")
            checks += result("Onboard test results (06)", FaultDecoder.hasPayload(monitors, bus, "06", listOf(0x46, 0x00), 6))
            if (detailed) {
                val supported = readAdvertised(0x46, "06", bus, monitors)
                supported.forEachIndexed { index, mid ->
                    progress("Reading onboard monitor results ${index + 1}/${supported.size}")
                    command("06%02X".format(Locale.US, mid))
                }
            }
        } else {
            checks += result("Onboard test results (06)", false, no = "CAN monitor discovery not applicable; legacy testing not implemented")
        }
        progress("Checking vehicle identification")
        val info = command("0900")
        checks += result("Vehicle information support (09)", FaultDecoder.hasPayload(info, bus, "09", listOf(0x49, 0x00), 6))
        val identity = readIdentity(bus)
        checks += result("Vehicle VIN (09 02)", identity != null, "Vehicle identity verified", "VIN unavailable or ambiguous; saved results cannot identify this ECU on reconnect")
        val calibration = command("0904")
        checks += result("Calibration information (09 04)", FaultDecoder.hasPayload(calibration, bus, "09", listOf(0x49, 0x04), 4))

        progress("Checking adapter CAN header visibility")
        if (bus.isCan) {
            val headerSetting = command("ATH1")
            val headerData = if (headerSetting.contains("OK", true)) {
                val first = command("0100")
                if (detailed) {
                    // Collect ECU addresses for support pages and a few known read-only replies.
                    for (pid in inventory.advertised.filter { it in 1..255 && (it % 32 == 0 || it in setOf(1, 5, 12, 13)) }.sorted()) {
                        command(ObdProtocol.request(pid))
                    }
                    for (category in FaultCategory.entries) command(category.request)
                }
                first
            } else ""
            // Always restore normal ELM formatting before telemetry resumes; interrupted transports are closed.
            if (!command("ATH0").contains("OK", true)) throw java.io.IOException("Could not restore adapter headers")
            checks += result("CAN header / ECU addressing", FaultDecoder.hasHeaderedPayload(headerData, bus, "0100", listOf(0x41, 0x00), 6),
                "CAN header and valid payload received", "Header support not confirmed")
        } else {
            checks += result("CAN header / ECU addressing", false, no = "Connected protocol is not identified as CAN")
        }

        return inventory to CapabilityReport(address, identity, adapterId = adapterId, adapterDescription = description,
            protocol = protocol, protocolNumber = protocolNumber, voltage = voltage,
            signals = CapabilityLogic.afterProbe(inventory, successful), checks = checks)
    }
}
