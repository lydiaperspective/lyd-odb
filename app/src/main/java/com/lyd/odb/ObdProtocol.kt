package com.lyd.odb

/** Standard SAE J1979 Mode 01 requests; metric units. No vehicle-specific write commands. */
enum class Signal(val title: String, val unit: String, val pid: Int?, val bytes: Int, val min: Double, val max: Double, val precision: Int = 0) {
    RPM("Engine speed", "rpm", 0x0C, 2, 0.0, 8000.0),
    SPEED("Vehicle speed", "km/h", 0x0D, 1, 0.0, 200.0),
    COOLANT("Coolant temperature", "°C", 0x05, 1, -40.0, 130.0),
    LOAD("Engine load", "%", 0x04, 1, 0.0, 100.0),
    THROTTLE("Throttle position", "%", 0x11, 1, 0.0, 100.0, 1),
    INTAKE_TEMP("Intake air temperature", "°C", 0x0F, 1, -40.0, 100.0),
    MAP("Manifold pressure", "kPa", 0x0B, 1, 0.0, 255.0),
    MAF("Mass air flow", "g/s", 0x10, 2, 0.0, 150.0, 2),
    SHORT_TRIM("Short-term fuel trim B1", "%", 0x06, 1, -100.0, 100.0, 1),
    LONG_TRIM("Long-term fuel trim B1", "%", 0x07, 1, -100.0, 100.0, 1),
    FUEL_LEVEL("Fuel level", "%", 0x2F, 1, 0.0, 100.0, 1),
    VOLTAGE("Control module voltage", "V", 0x42, 2, 0.0, 18.0, 2),
    TIMING("Ignition timing advance", "°", 0x0E, 1, -64.0, 64.0, 1),
    OIL_TEMP("Oil temperature", "°C", 0x5C, 1, -40.0, 150.0),
    FUEL_RATE("Fuel rate", "L/h", null, 0, 0.0, 30.0, 2),
    ECONOMY("Instant fuel economy", "L/100 km", null, 0, 0.0, 30.0, 1),
    ECU_FUEL_RATE("ECU fuel rate", "L/h", 0x5E, 2, 0.0, 30.0, 2);

    fun decode(data: List<Int>): Double? {
        if (pid == null || data.size < bytes) return null
        val a = data[0].toDouble()
        val word = if (bytes == 2) a * 256 + data[1] else a
        return when (this) {
            RPM -> word / 4
            SPEED, MAP -> a
            COOLANT, INTAKE_TEMP, OIL_TEMP -> a - 40
            LOAD, THROTTLE, FUEL_LEVEL -> a * 100 / 255
            MAF -> word / 100
            SHORT_TRIM, LONG_TRIM -> a * 100 / 128 - 100
            VOLTAGE -> word / 1000
            TIMING -> a / 2 - 64
            ECU_FUEL_RATE -> word * 0.05
            FUEL_RATE, ECONOMY -> null
        }
    }
}

data class Reading(val value: Double, val estimated: Boolean = false)

object ObdProtocol {
    fun request(pid: Int) = "01%02X".format(java.util.Locale.US, pid)

    /** Expected ELM formatting: echo, headers and line feeds disabled; whitespace optional. */
    fun responses(raw: String, pid: Int, bytes: Int): List<List<Int>> {
        val prefix = "41%02X".format(java.util.Locale.US, pid)
        return raw.split(Regex("[\\r\\n>]+")).mapNotNull { line ->
            val clean = line.trim().replace(Regex("\\s+"), "").uppercase(java.util.Locale.US)
            if (!clean.startsWith(prefix) || clean.length < 4 + bytes * 2) return@mapNotNull null
            val payload = clean.substring(4, 4 + bytes * 2)
            if (payload.any { it !in "0123456789ABCDEF" }) return@mapNotNull null
            payload.chunked(2).map { it.toInt(16) }
        }
    }
    fun supported(raw: String, base: Int): Set<Int> = responses(raw, base, 4)
        .flatMap { data -> (1..32).filter { offset ->
            data[(offset - 1) / 8] and (0x80 shr ((offset - 1) % 8)) != 0
        }.map { base + it } }.toSet()

    fun decode(raw: String, signal: Signal): Reading? {
        val pid = signal.pid ?: return null
        return responses(raw, pid, signal.bytes).firstOrNull()?.let { signal.decode(it) }?.let { Reading(it) }
    }

    /** Only fresh samples from this same sweep are used; no idle division or invented readings. */
    fun derive(values: Map<Signal, Reading>): Map<Signal, Reading> {
        val rate = values[Signal.ECU_FUEL_RATE] ?: values[Signal.MAF]?.let {
            // Gasoline approximation: 14.7:1 stoichiometric air/fuel ratio and 0.745 kg/L.
            Reading(it.value * 3600.0 / (14.7 * 745.0), estimated = true)
        }
        val speed = values[Signal.SPEED]?.value
        return buildMap {
            if (rate != null) put(Signal.FUEL_RATE, rate)
            if (rate != null && speed != null && speed > 0) {
                put(Signal.ECONOMY, Reading(rate.value * 100 / speed, rate.estimated))
            }
        }
    }
    fun available(signal: Signal, supported: Set<Int>): Boolean = when (signal) {
        Signal.FUEL_RATE -> 0x5E in supported || 0x10 in supported
        Signal.ECONOMY -> 0x0D in supported && (0x5E in supported || 0x10 in supported)
        else -> signal.pid in supported
    }

    fun requests(selected: Set<Signal>, supported: Set<Int>): List<Signal> {
        val wanted = selected.toMutableSet()
        if (Signal.ECONOMY in wanted) wanted.add(Signal.SPEED)
        if (Signal.ECONOMY in wanted || Signal.FUEL_RATE in wanted) {
            // Poll both if offered; fallback to MAF only when a fresh direct value is unavailable.
            wanted.add(Signal.ECU_FUEL_RATE)
            wanted.add(Signal.MAF)
        }
        return Signal.entries.filter { it in wanted && it.pid != null && it.pid in supported }
    }
}
