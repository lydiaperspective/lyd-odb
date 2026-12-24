package com.lyd.odb

import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class MaintenanceTest {
    @Test fun totalsUseIntegerCentsAndRetainUnknownPrices() {
        val r = MaintenanceRecord(kind = MaintenanceKind.ORDER, title = "Oil service", parts = listOf(
            PartLine(name = "Oil", quantity = 4, unitCents = 1299), PartLine(name = "Filter", unitCents = 899), PartLine(name = "Washer")
        ), laborCents = 2500, otherCents = 300)
        assertEquals(6095L, r.partsCents)
        assertEquals(8895L, r.totalCents)
        assertEquals(1, r.unpricedParts)
        assertEquals("CAD 88.95", MaintenanceMoney.format(r.totalCents, r.currency))
    }
    @Test fun decimalValidationRejectsNegativeFractionalCentAndOverflow() {
        assertEquals(1234L, MaintenanceMoney.parse("12.34"))
        assertEquals(1000L, MaintenanceMoney.parse("10"))
        assertEquals(0L, MaintenanceMoney.parse("0.00"))
        listOf("-1", "1.001", "NaN", "Infinity", "", "9999999999999").forEach { assertNull(MaintenanceMoney.parse(it)) }
    }
    @Test fun completingKeepsEvidenceAndPartsAndMovesOrderOutOfPending() {
        val source = MaintenanceSource("Fault code", "P0171", "Stored scan")
        val pending = MaintenanceRecord(kind = MaintenanceKind.ORDER, title = "Investigate P0171", source = source,
            parts = listOf(PartLine(name = "Intake hose")), photos = listOf("photo.jpg"))
        val date = LocalDate.of(2026, 12, 24)
        val done = pending.complete(date, 180000, Instant.EPOCH)
        assertTrue(pending.pending)
        assertFalse(done.pending)
        assertEquals(pending.id, done.id)
        assertEquals(source, done.source)
        assertEquals(pending.parts, done.parts)
        assertEquals(pending.photos, done.photos)
        assertEquals(date, done.serviceDate)
        assertEquals(180000L, done.odometerKm)
    }
    @Test fun onlyHttpAndHttpsPartsLinksAllowed() {
        assertTrue(validPartsLink(""))
        assertTrue(validPartsLink("https://example.com/part?id=123"))
        assertFalse(validPartsLink("file:///etc/passwd"))
        assertFalse(validPartsLink("javascript:alert(1)"))
        assertFalse(validPartsLink("https://user:secret@example.com"))
    }
}
