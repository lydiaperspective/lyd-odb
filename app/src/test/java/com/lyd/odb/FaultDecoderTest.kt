package com.lyd.odb

import org.junit.Assert.*
import org.junit.Test

class FaultDecoderTest {
    @Test fun allFourCodeFamiliesAndHexDigits() {
        assertEquals("P0301", FaultDecoder.code(0x03, 0x01))
        assertEquals("C1234", FaultDecoder.code(0x52, 0x34))
        assertEquals("B2ABC", FaultDecoder.code(0xAA, 0xBC))
        assertEquals("U1016", FaultDecoder.code(0xD0, 0x16))
    }

    @Test fun detectsProtocolAndDecodesLegacyPadding() {
        assertEquals(ObdBus.CAN_11, ObdBus.fromElm("A6\r"))
        assertEquals(ObdBus.CAN_29, ObdBus.fromElm("9"))
        assertEquals(ObdBus.LEGACY, ObdBus.fromElm("A3"))
        assertEquals(ObdBus.UNKNOWN, ObdBus.fromElm("?"))
        val legacy = FaultDecoder.decode("43 01 33 00 00 00 00\r>", ObdBus.LEGACY, FaultCategory.STORED)
        assertEquals(FaultStatus.COMPLETE, legacy.status)
        assertEquals(listOf("P0133"), legacy.codes.map { it.code })
    }

    @Test fun handlesCanCountAndAllCategories() {
        val stored = FaultDecoder.decode("430203010420", ObdBus.CAN_11, FaultCategory.STORED)
        assertEquals(FaultStatus.COMPLETE, stored.status)
        assertEquals(listOf("P0301", "P0420"), stored.codes.map { it.code })
        val pending = FaultDecoder.decode("47 01 01 71", ObdBus.CAN_11, FaultCategory.PENDING)
        assertEquals(listOf("P0171"), pending.codes.map { it.code })
        val permanent = FaultDecoder.decode("4A010420", ObdBus.CAN_11, FaultCategory.PERMANENT)
        assertEquals(listOf("P0420"), permanent.codes.map { it.code })
    }

    @Test fun zeroCountIsNotSameAsNoResponseOrTruncation() {
        assertEquals(FaultStatus.COMPLETE, FaultDecoder.decode("43 00", ObdBus.CAN_11, FaultCategory.STORED).status)
        assertEquals(FaultStatus.NO_RESPONSE, FaultDecoder.decode("NO DATA", ObdBus.CAN_11, FaultCategory.STORED).status)
        assertEquals(FaultStatus.ERROR, FaultDecoder.decode("43 02 03 01", ObdBus.CAN_11, FaultCategory.STORED).status)
        assertEquals(FaultStatus.ERROR, FaultDecoder.decode("7F0311", ObdBus.CAN_11, FaultCategory.STORED).status)
        assertEquals(FaultStatus.PARTIAL, FaultDecoder.decode("43010301\r7F0311", ObdBus.CAN_11, FaultCategory.STORED).status)
    }

    @Test fun distinguishesEcuAndSupports29BitHeader() {
        val result = FaultDecoder.decode("7E8 04 43 01 03 01 00 00 00\r7E90443010301000000", ObdBus.CAN_11, FaultCategory.STORED)
        assertEquals(FaultStatus.COMPLETE, result.status)
        assertEquals(listOf(Fault("P0301", "7E8"), Fault("P0301", "7E9")), result.codes)
        val extended = FaultDecoder.decode("18 DA F1 10 04 47 01 01 71", ObdBus.CAN_29, FaultCategory.PENDING)
        assertEquals(listOf(Fault("P0171", "18DAF110")), extended.codes)
    }

    @Test fun assemblesInterleavedIsoTpByEcu() {
        val raw = "7E8 10 0A 43 04 03 01 03 02\r7E9 10 0A 43 04 01 71 01 72\r" +
            "7E8 21 03 03 03 04 00 00 00\r7E9 21 04 20 04 55 00 00 00"
        val result = FaultDecoder.decode(raw, ObdBus.CAN_11, FaultCategory.STORED)
        assertEquals(FaultStatus.COMPLETE, result.status)
        assertEquals(8, result.codes.size)
        assertTrue(Fault("P0304", "7E8") in result.codes)
        assertTrue(Fault("P0455", "7E9") in result.codes)
    }

    @Test fun numberedHeaderlessAndMissingFrames() {
        val valid = "00A\r0: 43 04 03 01 03 02\r1: 03 03 03 04"
        assertEquals(4, FaultDecoder.decode(valid, ObdBus.CAN_11, FaultCategory.STORED).codes.size)
        val broken = "00A\r0: 43 04 03 01 03 02\r2: 03 03 03 04"
        val result = FaultDecoder.decode(broken, ObdBus.CAN_11, FaultCategory.STORED)
        assertEquals(FaultStatus.ERROR, result.status)
        assertTrue(result.codes.isEmpty())
    }

    @Test fun monitorStateAndClearPreconditions() {
        assertEquals(MonitorStatus(true, 2), FaultDecoder.monitor("410182000000"))
        assertEquals(MonitorStatus(null, null), FaultDecoder.monitor("NO DATA"))
        assertTrue(FaultDecoder.safeToClear("410C0000", "410D00"))
        assertFalse(FaultDecoder.safeToClear("410C0001", "410D00"))
        assertFalse(FaultDecoder.safeToClear("410C0000", "410D01"))
        assertFalse(FaultDecoder.safeToClear("NO DATA", "410D00"))
        assertFalse(FaultDecoder.safeToClear("410C0000\r410C0001", "410D00"))
    }

    @Test fun positiveClearAcknowledgementOnly() {
        assertTrue(FaultDecoder.clearAcknowledged("44", ObdBus.CAN_11))
        assertTrue(FaultDecoder.clearAcknowledged("7E8 01 44", ObdBus.CAN_11))
        assertFalse(FaultDecoder.clearAcknowledged("NO DATA", ObdBus.CAN_11))
        assertFalse(FaultDecoder.clearAcknowledged("7F0422", ObdBus.CAN_11))
        assertFalse(FaultDecoder.clearAcknowledged("44\r7F0422", ObdBus.CAN_11))
    }
}
