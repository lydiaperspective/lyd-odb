package com.lyd.odb

import java.time.Instant
import java.util.Locale
import java.util.UUID

enum class WarningPriority(val label: String) { CAUTION("Check soon"), HIGH("High priority") }

enum class WarningRule(val title: String, val priority: WarningPriority, val triggerMs: Long, val detail: String, val nextStep: String) {
    COOLANT_HIGH("Sustained high coolant temperature", WarningPriority.HIGH, 10_000,
        "Coolant temperature at least 115°C while the engine is running. This may indicate a cooling-system issue or inaccurate temperature signal.",
        "Check the vehicle's temperature gauge and warning lights. If overheating is indicated, pull over safely and follow the owner's manual. Never open a hot coolant cap."),
    OIL_HIGH("Sustained high oil temperature", WarningPriority.CAUTION, 30_000,
        "Reported oil temperature at least 140°C while the engine is running. Operating conditions and sensor accuracy may affect this reading.",
        "Check the vehicle's warnings and have persistent high readings investigated."),
    VOLTAGE_LOW("Low control-module voltage while running", WarningPriority.CAUTION, 60_000,
        "Control-module voltage at or below 11.8 V while RPM indicates a running engine. This may suggest a charging, power supply or measurement issue (related code example: P0562).",
        "Compare with the instrument-cluster warnings; have the charging system and connections checked if it persists."),
    VOLTAGE_HIGH("High control-module voltage while running", WarningPriority.CAUTION, 30_000,
        "Control-module voltage at or above 15.5 V while the engine is running. Charging strategies and temperature can affect voltage (related code example: P0563).",
        "Have persistent unusually high voltage verified with a suitable meter and the correct vehicle specifications."),
    FUEL_LEAN("Sustained positive fuel correction", WarningPriority.CAUTION, 45_000,
        "Combined bank 1 short- and long-term fuel trims at least +25 percentage points in warmed-up, closed-loop operation. This pattern can be associated with a lean-condition code such as P0171.",
        "Review fuel trims, intake air and fuel-system data, and any actual fault codes. Do not replace a component based on this pattern alone."),
    FUEL_RICH("Sustained negative fuel correction", WarningPriority.CAUTION, 45_000,
        "Combined bank 1 short- and long-term fuel trims at or below -25 percentage points in warmed-up, closed-loop operation. This pattern can be associated with a rich-condition code such as P0172.",
        "Review fuel trims, sensor data and any actual fault codes. Investigate possible causes before replacing parts.");

    val recoverMs: Long get() = 20_000L
}
enum class WarningStatus(val label: String) {
    ACTIVE("Detected"), DISMISSED("Dismissed"), RECOVERED("Pattern returned to normal"),
    IGNORED("Type ignored"), MONITOR_ENDED("Monitoring ended; recovery unknown")
}
data class WarningRecord(
    val id: String = UUID.randomUUID().toString(),
    val rule: WarningRule,
    val detectedAt: Instant,
    val evidence: String,
    val driveLog: String?,
    val status: WarningStatus = WarningStatus.ACTIVE,
    val endedAt: Instant? = null
)
data class WarningState(val records: List<WarningRecord> = emptyList(), val ignored: Set<WarningRule> = emptySet()) {
    val active get() = records.filter { it.status == WarningStatus.ACTIVE && it.rule !in ignored }
}
data class WarningSample(
    val time: Instant,
    val elapsedMs: Long,
    val readings: Map<Signal, Reading>,
    val closedLoop: Boolean?,
    val driveLog: String?
)
sealed interface WarningEvent {
    data class Detected(val record: WarningRecord) : WarningEvent
    data class Recovered(val rule: WarningRule, val time: Instant) : WarningEvent
}
data class WarningEvaluation(val events: List<WarningEvent>, val evaluated: Int)

/** Generic, conservative screening rules, not manufacturer-specific DTC detectors. */
class WarningEvaluator {
    private enum class Match { TRIGGER, RECOVER, BETWEEN, UNKNOWN }
    private data class Observation(val match: Match, val evidence: String = "")
    private data class Tracker(
        var lastSample: Long? = null,
        var matchSince: Long? = null,
        var matchSamples: Int = 0,
        var recoverSince: Long? = null,
        var recoverSamples: Int = 0,
        var open: Boolean = false
    ) {
        fun resetWindows() { matchSince = null; matchSamples = 0; recoverSince = null; recoverSamples = 0 }
    }
    private val trackers = WarningRule.entries.associateWith { Tracker() }.toMutableMap()

    fun resetRule(rule: WarningRule) { trackers[rule] = Tracker() }
    fun reset() { WarningRule.entries.forEach(::resetRule) }

    fun evaluate(sample: WarningSample, ignored: Set<WarningRule>): WarningEvaluation {
        val events = mutableListOf<WarningEvent>()
        var evaluated = 0
        for (rule in WarningRule.entries) {
            if (rule in ignored) { resetRule(rule); continue }
            val t = trackers.getValue(rule)
            val previous = t.lastSample
            if (previous != null && (sample.elapsedMs < previous || sample.elapsedMs - previous > 20_000L)) t.resetWindows()
            t.lastSample = sample.elapsedMs
            val observation = observe(rule, sample)
            if (observation.match != Match.UNKNOWN) evaluated++
            when (observation.match) {
                Match.TRIGGER -> {
                    t.recoverSince = null; t.recoverSamples = 0
                    if (!t.open) {
                        if (t.matchSince == null) t.matchSince = sample.elapsedMs
                        t.matchSamples++
                        val duration = sample.elapsedMs - checkNotNull(t.matchSince)
                        if (t.matchSamples >= 3 && duration >= rule.triggerMs) {
                            t.open = true
                            events += WarningEvent.Detected(WarningRecord(rule = rule, detectedAt = sample.time,
                                evidence = "${observation.evidence} • ${duration / 1000}s across ${t.matchSamples} samples", driveLog = sample.driveLog))
                            t.resetWindows()
                        }
                    }
                }
                Match.RECOVER -> {
                    t.matchSince = null; t.matchSamples = 0
                    if (t.open) {
                        if (t.recoverSince == null) t.recoverSince = sample.elapsedMs
                        t.recoverSamples++
                        if (t.recoverSamples >= 3 && sample.elapsedMs - checkNotNull(t.recoverSince) >= rule.recoverMs) {
                            events += WarningEvent.Recovered(rule, sample.time)
                            t.open = false
                            t.resetWindows()
                        }
                    }
                }
                Match.BETWEEN, Match.UNKNOWN -> t.resetWindows()
            }
        }
        return WarningEvaluation(events, evaluated)
    }

    private fun observe(rule: WarningRule, s: WarningSample): Observation {
        fun value(signal: Signal): Double? = s.readings[signal]?.takeIf { !it.estimated && it.value.isFinite() }?.value
        fun unknown() = Observation(Match.UNKNOWN)
        fun fmt(v: Double) = String.format(Locale.US, "%.1f", v)
        val rpm = value(Signal.RPM) ?: return unknown()
        if (rpm < 500) return unknown() // Key-on, cranking and engine-off are not normal recovery samples.
        fun high(v: Double, trigger: Double, recover: Double, unit: String): Observation {
            val match = when { v >= trigger -> Match.TRIGGER; v <= recover -> Match.RECOVER; else -> Match.BETWEEN }
            return Observation(match, "${fmt(v)} $unit at ${rpm.toInt()} rpm")
        }
        fun low(v: Double, trigger: Double, recover: Double, unit: String): Observation {
            val match = when { v <= trigger -> Match.TRIGGER; v >= recover -> Match.RECOVER; else -> Match.BETWEEN }
            return Observation(match, "${fmt(v)} $unit at ${rpm.toInt()} rpm")
        }
        return when (rule) {
            WarningRule.COOLANT_HIGH -> high(value(Signal.COOLANT) ?: return unknown(), 115.0, 105.0, "°C")
            WarningRule.OIL_HIGH -> high(value(Signal.OIL_TEMP) ?: return unknown(), 140.0, 130.0, "°C")
            WarningRule.VOLTAGE_LOW -> low(value(Signal.VOLTAGE) ?: return unknown(), 11.8, 12.5, "V")
            WarningRule.VOLTAGE_HIGH -> high(value(Signal.VOLTAGE) ?: return unknown(), 15.5, 15.0, "V")
            WarningRule.FUEL_LEAN, WarningRule.FUEL_RICH -> {
                val coolant = value(Signal.COOLANT) ?: return unknown()
                val st = value(Signal.SHORT_TRIM) ?: return unknown()
                val lt = value(Signal.LONG_TRIM) ?: return unknown()
                val load = value(Signal.LOAD)
                if (s.closedLoop != true || coolant < 70 || rpm !in 650.0..3500.0 || (load != null && load > 75)) return unknown()
                val combined = st + lt
                val match = if (rule == WarningRule.FUEL_LEAN) {
                    when { combined >= 25 -> Match.TRIGGER; combined <= 15 -> Match.RECOVER; else -> Match.BETWEEN }
                } else {
                    when { combined <= -25 -> Match.TRIGGER; combined >= -15 -> Match.RECOVER; else -> Match.BETWEEN }
                }
                Observation(match, "STFT ${fmt(st)}%, LTFT ${fmt(lt)}% (combined ${fmt(combined)} pp), ${fmt(coolant)}°C, ${rpm.toInt()} rpm, closed loop")
            }
        }
    }
}
