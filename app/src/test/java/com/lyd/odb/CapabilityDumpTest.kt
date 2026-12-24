package com.lyd.odb

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CapabilityDumpTest {
    @Test fun capturesExactRawRepliesAndHidesVinAndExceptionMessage() = runBlocking {
        val capture = CapabilityCapture(true)
        val raw = "410C1234\rNO DATA\r"
        assertEquals(raw, capture.query("010C") { raw })
        val secret = "4902013144344750303052353542313233343536"
        assertEquals(secret, capture.query("0902") { secret })
        try {
            capture.query("010D") { throw IOException("private Bluetooth address AA:BB:CC:DD:EE:FF") }
            fail("Expected transport failure")
        } catch (_: IOException) {}
        val dump = capture.finish(null, "IOException")
        val exported = dump.render("0.1.test", 35)
        assertEquals(raw, dump.entries[0].response)
        assertTrue(dump.entries[2].failed)
        assertFalse(dump.completed)
        assertTrue(exported.contains("VIN response omitted"))
        assertFalse(exported.contains(secret))
        assertFalse(exported.contains("AA:BB"))
        assertTrue(exported.contains("NO DATA"))
        assertTrue(exported.contains("IOException"))
    }

    @Test fun captureBoundsLongReplies() = runBlocking {
        val capture = CapabilityCapture(false)
        capture.query("0100") { "X".repeat(9000) }
        val dump = capture.finish(null, null)
        assertTrue(dump.truncated)
        assertEquals(8192, dump.entries.single().response.length)
    }

    @Test fun detailedProbeFollowsAdvertisedPagesAndReadsOnlyAdvertisedExtraResults() = runBlocking {
        val commands = mutableListOf<String>()
        var headers = false
        val probe = CapabilityProbe({ cmd ->
            commands += cmd
            when (cmd) {
                "ATDPN" -> "A6"
                "0100" -> if (headers) "7E8 06 41 00 00 18 00 01" else "410000180001"
                "0120" -> "412000000001"
                "0140" -> "414000000001"
                "0160" -> "416000000001"
                "0180" -> "418080000000"
                "0181" -> "418100"
                "020000" -> "42000080000000"
                "020100" -> "42010000000000"
                "0600" -> "460080000001"
                "0620" -> "462040000000"
                "0601" -> "460100"
                "0622" -> "462200"
                "ATH1" -> { headers = true; "OK" }
                "ATH0" -> { headers = false; "OK" }
                else -> "NO DATA"
            }
        })
        val (inventory, _) = probe.run("AA", detailed = true)
        assertTrue(0x81 in inventory.advertised)
        assertTrue(commands.containsAll(listOf("0180", "0181", "020100", "0620", "0601", "0622")))
        assertFalse(commands.any { it == "04" || it.startsWith("08") || it == "0602" || it == "0640" || it == "020200" })
        assertFalse(headers)
        assertEquals("ATH0", commands.last())
    }
}
