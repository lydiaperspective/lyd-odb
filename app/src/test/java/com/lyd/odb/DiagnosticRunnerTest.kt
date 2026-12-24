package com.lyd.odb

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class DiagnosticRunnerTest {
    private class Fixture {
        val commands = mutableListOf<String>()
        val records = mutableListOf<DiagnosticScan>()
        var rpm = "410C0000"
        var stored = "7E8 04 43 01 03 01"
        var failSave = false
        var failClearTransport = false
        val runner = DiagnosticRunner({ cmd ->
            commands += cmd
            when (cmd) {
                "010C" -> rpm
                "010D" -> "410D00"
                "ATDPN" -> "A6"
                "0101" -> "410181000000"
                "ATH1", "ATH0" -> "OK"
                "03" -> stored
                "07" -> "7E8 02 47 00"
                "0A" -> "7E8 02 4A 00"
                "04" -> {
                    if (failClearTransport) throw IOException("Lost link")
                    stored = "7E8 02 43 00"
                    "44"
                }
                else -> error("Unexpected command")
            }
        }, { scan ->
            if (failSave) throw IOException("Disk unavailable")
            records += scan
        })
    }

    @Test fun readOnlyScanDoesNotClear() = runBlocking {
        val f = Fixture()
        val scan = f.runner.scan(ScanReason.RECORDING, "drive-1.csv")
        assertEquals("drive-1.csv", scan.driveLog)
        assertEquals(listOf("P0301"), scan.results.first().codes.map { it.code })
        assertFalse("04" in f.commands)
        assertEquals("ATH0", f.commands.last())
    }

    @Test fun clearPersistsBeforeAndRescansAfter() = runBlocking {
        val f = Fixture()
        val result = f.runner.clear()
        assertTrue(result.contains("acknowledged"))
        assertEquals(1, f.commands.count { it == "04" })
        assertEquals(listOf("010C", "010D"), f.commands.subList(f.commands.indexOf("04") - 2, f.commands.indexOf("04")))
        assertEquals(ScanReason.BEFORE_CLEAR, f.records.first().reason)
        assertTrue(f.records.any { it.clearOutcome == "Clear requested; outcome not confirmed" })
        assertEquals(ScanReason.AFTER_CLEAR, f.records.last().reason)
        assertEquals(emptyList<Fault>(), f.records.last().results.first().codes)
    }

    @Test fun runningEngineCannotClear() = runBlocking {
        val f = Fixture()
        f.rpm = "410C0100"
        assertTrue(f.runner.clear().startsWith("Clear not sent"))
        assertFalse("04" in f.commands)
    }

    @Test fun partialStoredResponseCannotClear() = runBlocking {
        val f = Fixture()
        f.stored = "NO DATA"
        assertTrue(f.runner.clear().startsWith("Clear not sent"))
        assertFalse("04" in f.commands)
    }

    @Test fun failedPreClearStorageCannotClear() = runBlocking {
        val f = Fixture()
        f.failSave = true
        assertTrue(runCatching { f.runner.clear() }.isFailure)
        assertFalse("04" in f.commands)
    }

    @Test fun lostClearResponseRemainsUnconfirmedAndNeverRetries() = runBlocking {
        val f = Fixture()
        f.failClearTransport = true
        assertTrue(runCatching { f.runner.clear() }.isFailure)
        assertEquals("Clear requested; outcome not confirmed", f.records.last().clearOutcome)
        assertEquals(1, f.commands.count { it == "04" })
    }
}
