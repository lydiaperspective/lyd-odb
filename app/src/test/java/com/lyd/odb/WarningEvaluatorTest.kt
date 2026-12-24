package com.lyd.odb

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class WarningEvaluatorTest {
    private fun sample(t: Long, readings: Map<Signal, Double>, closed: Boolean? = null) = WarningSample(
        Instant.EPOCH.plusMillis(t), t, readings.mapValues { Reading(it.value) }, closed, "drive.csv")
    private fun coolant(temp: Double) = mapOf(Signal.RPM to 1000.0, Signal.COOLANT to temp)
    private fun voltage(v: Double, rpm: Double = 900.0) = mapOf(Signal.RPM to rpm, Signal.VOLTAGE to v)
    private fun trims(st: Double, lt: Double, temp: Double = 90.0) = mapOf(
        Signal.RPM to 1000.0, Signal.COOLANT to temp, Signal.SHORT_TRIM to st, Signal.LONG_TRIM to lt, Signal.LOAD to 20.0)

    @Test fun coolantRequiresSustainedPatternAndRecoversBeforeRearming() {
        val e = WarningEvaluator()
        fun at(t: Long, temp: Double) = e.evaluate(sample(t, coolant(temp)), emptySet()).events
        assertTrue(at(0, 116.0).isEmpty())
        assertTrue(at(5000, 100.0).isEmpty())
        assertTrue(at(10000, 117.0).isEmpty())
        assertTrue(at(15000, 117.0).isEmpty())
        val detected = at(20000, 118.0).single() as WarningEvent.Detected
        assertEquals(WarningRule.COOLANT_HIGH, detected.record.rule)
        assertEquals("drive.csv", detected.record.driveLog)
        assertTrue(at(25000, 120.0).isEmpty())
        for (t in 30000L..45000L step 5000) assertTrue(at(t, 104.0).isEmpty())
        assertEquals(WarningRule.COOLANT_HIGH, (at(50000, 104.0).single() as WarningEvent.Recovered).rule)
        assertTrue(at(55000, 118.0).isEmpty())
        assertTrue(at(60000, 118.0).isEmpty())
        assertTrue(at(65000, 118.0).single() is WarningEvent.Detected)
    }

    @Test fun missingSamplesAndLongGapsBreakTriggerWindow() {
        val e = WarningEvaluator()
        fun at(t: Long, readings: Map<Signal, Double>) = e.evaluate(sample(t, readings), emptySet()).events
        assertTrue(at(0, coolant(120.0)).isEmpty())
        assertTrue(at(5000, coolant(120.0)).isEmpty())
        assertTrue(at(10000, emptyMap()).isEmpty())
        assertTrue(at(15000, coolant(120.0)).isEmpty())
        assertTrue(at(40000, coolant(120.0)).isEmpty())
        assertTrue(at(45000, coolant(120.0)).isEmpty())
        assertTrue(at(50000, coolant(120.0)).single() is WarningEvent.Detected)
    }

    @Test fun lowVoltageRequiresRunningEngineAndFullMinute() {
        val e = WarningEvaluator()
        for (t in 0L..70000L step 5000) assertTrue(e.evaluate(sample(t, voltage(11.0, 0.0)), emptySet()).events.isEmpty())
        for (t in 75000L..130000L step 5000) assertTrue(e.evaluate(sample(t, voltage(11.0)), emptySet()).events.isEmpty())
        assertEquals(WarningRule.VOLTAGE_LOW, (e.evaluate(sample(135000, voltage(11.0)), emptySet()).events.single() as WarningEvent.Detected).record.rule)
    }

    @Test fun fuelTrimRequiresWarmClosedLoopAndIgnoresExcludedRule() {
        val e = WarningEvaluator()
        for (t in 0L..50000L step 5000) assertTrue(e.evaluate(sample(t, trims(20.0, 10.0), false), emptySet()).events.isEmpty())
        for (t in 55000L..105000L step 5000) assertTrue(e.evaluate(sample(t, trims(20.0, 10.0, 50.0), true), emptySet()).events.isEmpty())
        for (t in 110000L..165000L step 5000) assertTrue(e.evaluate(sample(t, trims(20.0, 10.0), true), setOf(WarningRule.FUEL_LEAN)).events.isEmpty())
        e.resetRule(WarningRule.FUEL_LEAN)
        for (t in 170000L..210000L step 5000) assertTrue(e.evaluate(sample(t, trims(20.0, 10.0), true), emptySet()).events.isEmpty())
        assertEquals(WarningRule.FUEL_LEAN, (e.evaluate(sample(215000, trims(20.0, 10.0), true), emptySet()).events.single() as WarningEvent.Detected).record.rule)
    }
}
