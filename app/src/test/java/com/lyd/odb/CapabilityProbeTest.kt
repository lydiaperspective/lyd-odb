package com.lyd.odb

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class CapabilityProbeTest {
    @Test fun missingContinuationIsUnknownNotUnsupported() = runBlocking {
        val queried = mutableListOf<Int>()
        val inventory = PidInventory.discover {
            queried += it
            if (it == 0) "410080000001" else "NO DATA"
        }
        assertEquals(listOf(0, 0x20), queried)
        assertEquals(CapabilityStatus.ADVERTISED, inventory.status(1))
        assertEquals(CapabilityStatus.UNAVAILABLE, inventory.status(0x0C))
        assertEquals(CapabilityStatus.UNKNOWN, inventory.status(0x42))
    }

    @Test fun explicitEndOfBitmapMarksLaterPidsUnavailable() = runBlocking {
        val queried = mutableListOf<Int>()
        val inventory = PidInventory.discover {
            queried += it
            "410000180000"
        }
        assertEquals(listOf(0), queried)
        assertEquals(CapabilityStatus.ADVERTISED, inventory.status(0x0C))
        assertEquals(CapabilityStatus.ADVERTISED, inventory.status(0x0D))
        assertEquals(CapabilityStatus.UNAVAILABLE, inventory.status(0x5E))
    }

    @Test fun successfulProbeOverridesMisreportedBitmapAndDerivedAvailability() {
        val inventory = PidInventory(setOf(0x0C, 0x0D), (1..0x80).toSet())
        val statuses = CapabilityLogic.afterProbe(inventory, setOf(Signal.MAF, Signal.SPEED))
        assertEquals(CapabilityStatus.VERIFIED, statuses[Signal.MAF])
        assertEquals(CapabilityStatus.VERIFIED, statuses[Signal.FUEL_RATE])
        assertEquals(CapabilityStatus.VERIFIED, statuses[Signal.ECONOMY])
        assertEquals(CapabilityStatus.ADVERTISED, statuses[Signal.RPM])
        assertEquals(CapabilityStatus.UNAVAILABLE, statuses[Signal.OIL_TEMP])
    }

    @Test fun missingDataDoesNotDisableAdvertisedOrUnknownAndSelectionRetainsPreferences() {
        val inventory = PidInventory(setOf(0x0C), (1..32).toSet())
        val statuses = CapabilityLogic.afterProbe(inventory, emptySet())
        assertEquals(CapabilityStatus.ADVERTISED, statuses[Signal.RPM])
        assertEquals(CapabilityStatus.UNKNOWN, statuses[Signal.OIL_TEMP])
        val preferred = setOf(Signal.RPM, Signal.OIL_TEMP, Signal.COOLANT)
        assertEquals(setOf(Signal.RPM, Signal.OIL_TEMP), CapabilityLogic.enabledSelection(preferred, statuses))
        assertEquals(preferred, CapabilityLogic.enabledSelection(preferred, emptyMap()))
    }

    @Test fun freshAdvertisedSupportOverridesHistoricalNegative() {
        val saved = CapabilityReport("AA", VehicleIdentity("id", "123456"), Instant.EPOCH,
            null, null, null, null, null, mapOf(Signal.RPM to CapabilityStatus.UNAVAILABLE), emptyList())
        assertEquals(CapabilityStatus.ADVERTISED,
            CapabilityLogic.current(PidInventory(setOf(0x0C), (1..32).toSet()), saved)[Signal.RPM])
    }

    @Test fun derivesUnavailabilityOnlyWhenDependenciesAreConfirmedAbsent() {
        val base = mapOf(Signal.SPEED to CapabilityStatus.VERIFIED,
            Signal.MAF to CapabilityStatus.UNAVAILABLE, Signal.ECU_FUEL_RATE to CapabilityStatus.UNKNOWN)
        assertEquals(CapabilityStatus.UNKNOWN, CapabilityLogic.derive(base)[Signal.ECONOMY])
        assertEquals(CapabilityStatus.UNAVAILABLE, CapabilityLogic.derive(base + (Signal.ECU_FUEL_RATE to CapabilityStatus.UNAVAILABLE))[Signal.ECONOMY])
    }

    @Test fun vinAssemblesCanAndLegacyAndRejectsMalformed() {
        val can = "014\r0: 49 02 01 31 44 34\r1: 47 50 30 30 52 35 35\r2: 42 31 32 33 34 35 36"
        val legacy = "49020100000031\r49020244344750\r49020330305235\r49020435423132\r49020533343536"
        assertEquals("1D4GP00R55B123456", FaultDecoder.vehicleVin(can, ObdBus.CAN_11))
        assertEquals("1D4GP00R55B123456", FaultDecoder.vehicleVin(legacy, ObdBus.LEGACY))
        assertNull(FaultDecoder.vehicleVin(can.replace("2:", "3:"), ObdBus.CAN_11))
        val v = VehicleIdentity.fromVin("1D4GP00R55B123456")
        assertEquals("123456", v.suffix)
        assertEquals(64, v.key.length)
        assertNotEquals(v.key, VehicleIdentity.fromVin("1D4GP00R55B123457").key)
    }

    @Test fun fullProbeUsesReadOnlyRequestsAndRestoresHeaders() = runBlocking {
        val commands = mutableListOf<String>()
        var headers = false
        val probe = CapabilityProbe({ cmd ->
            commands += cmd
            when (cmd) {
                "ATI" -> "ELM327 v2.3"
                "AT@1" -> "OBDII to RS232 Interpreter"
                "ATDP" -> "AUTO, ISO 15765-4 (CAN 11/500)"
                "ATDPN" -> "A6"
                "ATRV" -> "12.5V"
                "0100" -> if (headers) "7E8 06 41 00 00 19 00 00" else "410000190000"
                "010C" -> "410C0000"
                "010D" -> "410D00"
                "0110" -> "41100001"
                "0101" -> "410100000000"
                "03" -> "4300"
                "07" -> "4700"
                "0A" -> "4A00"
                "0600" -> "460080000000"
                "0900" -> "490040000000"
                "0902" -> "014\r0:490201314434\r1:47503030523535\r2:42313233343536"
                "0904" -> "49040141"
                "ATH1" -> { headers = true; "OK" }
                "ATH0" -> { headers = false; "OK" }
                else -> "NO DATA"
            }
        })
        val (_, report) = probe.run("AA")
        assertEquals("ELM327 v2.3", report.adapterId)
        assertEquals(12.5, report.voltage!!, 0.001)
        assertEquals(CapabilityStatus.VERIFIED, report.signals[Signal.ECONOMY])
        assertEquals(CapabilityStatus.UNAVAILABLE, report.signals[Signal.OIL_TEMP])
        assertEquals("123456", report.identity!!.suffix)
        assertTrue(report.checks.any { it.title.contains("CAN header") && it.status == CapabilityStatus.VERIFIED })
        assertTrue(report.checks.any { it.title.contains("Freeze-frame") && it.status == CapabilityStatus.UNKNOWN })
        assertFalse(headers)
        assertEquals("ATH0", commands.last())
        assertFalse(commands.any { it == "04" || it.startsWith("08") })
    }
}
