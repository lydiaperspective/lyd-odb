package com.lyd.odb

import org.junit.Assert.*
import org.junit.Test

class DashboardProfilesTest {
    @Test fun migratePreservesOldDisplayIdsAndOrder() {
        val gauges = listOf(Gauge("one", Signal.RPM, DisplayType.DIAL), Gauge("two", Signal.SPEED, DisplayType.NUMBER))
        val layouts = DashboardLayouts.migrate(gauges)
        assertEquals("Default", layouts.active.name)
        assertEquals(gauges, layouts.active.pages.single().gauges)
    }
    @Test fun copiesAreIndependentAndSwitchingRetainsBothLayouts() {
        val original = DashboardLayouts.migrate(listOf(Gauge(signal = Signal.RPM, type = DisplayType.DIAL)))
        val duplicate = original.active.copyAs("Diagnostics")
        val second = DashboardPage(name = "Voltage", gauges = listOf(Gauge(signal = Signal.VOLTAGE, type = DisplayType.NUMBER)))
        val result = original.add(duplicate).updateProfile(duplicate.id) { it.copy(pages = it.pages + second) }
        assertEquals(2, result.active.pages.size)
        assertNotEquals(original.active.pages.first().id, duplicate.pages.first().id)
        assertNotEquals(original.active.pages.first().gauges.first().id, duplicate.pages.first().gauges.first().id)
        assertEquals(1, result.select(original.activeId).active.pages.size)
        val updated = result.updatePage(duplicate.id, second.id) { it.copy(gauges = emptyList()) }
        assertTrue(updated.active.pages.last().gauges.isEmpty())
        assertEquals(1, result.active.pages.last().gauges.size)
    }
    @Test fun lastProfileAndLastPageCannotBeDeleted() {
        val l = DashboardLayouts.migrate(emptyList())
        assertEquals(l, l.delete(l.activeId))
        assertEquals(l, l.removePage(l.activeId, l.active.pages.single().id))
        val withCopy = l.add(l.active.copyAs("Other"))
        assertEquals(l.activeId, withCopy.delete(withCopy.activeId).activeId)
    }
    @Test fun pickerIncludesOnlyVerifiedSources() {
        assertEquals(listOf(Signal.RPM), CapabilityLogic.verifiedDashboardSignals(mapOf(
            Signal.RPM to CapabilityStatus.VERIFIED, Signal.SPEED to CapabilityStatus.ADVERTISED,
            Signal.COOLANT to CapabilityStatus.UNAVAILABLE, Signal.OIL_TEMP to CapabilityStatus.UNKNOWN)))
        assertTrue(CapabilityLogic.verifiedDashboardSignals(emptyMap()).isEmpty())
    }
}
