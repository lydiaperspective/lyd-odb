package com.lyd.odb

import org.junit.Assert.*
import org.junit.Test

class ObdProtocolTest {
    @Test fun rpmAndSpeedDecode() {
        assertEquals(1726.0, ObdProtocol.decode("010C\r41 0C 1A F8\r>", Signal.RPM)!!.value, 0.001)
        assertEquals(88.0, ObdProtocol.decode("410D58\r>", Signal.SPEED)!!.value, 0.001)
    }
    @Test fun signedAndScaledSignals() {
        assertEquals(90.0, ObdProtocol.decode("410582", Signal.COOLANT)!!.value, 0.001)
        assertEquals(-25.0, ObdProtocol.decode("410660", Signal.SHORT_TRIM)!!.value, 0.001)
        assertEquals(14.0, ObdProtocol.decode("414236B0", Signal.VOLTAGE)!!.value, 0.001)
        assertEquals(6.0, ObdProtocol.decode("415E0078", Signal.ECU_FUEL_RATE)!!.value, 0.001)
    }
    @Test fun unsupportedOrMalformedValuesAreNotZero() {
        assertNull(ObdProtocol.decode("NO DATA\r>", Signal.RPM))
        assertNull(ObdProtocol.decode("410CXX11", Signal.RPM))
        assertNull(ObdProtocol.decode("410C1A", Signal.RPM))
        assertNull(ObdProtocol.decode("410D58", Signal.RPM))
    }
    @Test fun pidBitmapSupportsContinuationAndMultipleResponses() {
        assertEquals(setOf(1, 8, 32), ObdProtocol.supported("SEARCHING...\r41 00 81 00 00 01\r>", 0))
        assertEquals(setOf(33, 34), ObdProtocol.supported("412080000000\r412040000000", 32))
    }
    @Test fun directFuelRateAndStationaryEconomy() {
        val sample = mapOf(Signal.ECU_FUEL_RATE to Reading(6.0), Signal.SPEED to Reading(80.0), Signal.MAF to Reading(9.0))
        val derived = ObdProtocol.derive(sample)
        assertEquals(7.5, derived[Signal.ECONOMY]!!.value, 0.001)
        assertFalse(derived[Signal.ECONOMY]!!.estimated)
        assertNull(ObdProtocol.derive(sample + (Signal.SPEED to Reading(0.0)))[Signal.ECONOMY])
    }
    @Test fun massAirflowFallbackIsEstimatedAndNeedsSpeed() {
        val derived = ObdProtocol.derive(mapOf(Signal.MAF to Reading(10.0)))
        assertTrue(derived[Signal.FUEL_RATE]!!.estimated)
        assertEquals(3.287, derived[Signal.FUEL_RATE]!!.value, 0.002)
        assertNull(derived[Signal.ECONOMY])
        assertTrue(ObdProtocol.derive(emptyMap()).isEmpty())
    }
    @Test fun onlySelectedOrDependencySignalsAreRequested() {
        assertEquals(listOf(Signal.SPEED, Signal.MAF), ObdProtocol.requests(setOf(Signal.ECONOMY), setOf(0x0D, 0x10, 0x0C)))
        assertEquals(listOf(Signal.RPM), ObdProtocol.requests(setOf(Signal.RPM), setOf(0x0C, 0x10)))
        assertFalse(ObdProtocol.available(Signal.ECONOMY, setOf(0x0D)))
    }
}
