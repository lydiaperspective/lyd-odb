package com.lyd.odb

import org.junit.Assert.*
import org.junit.Test

class AutoStartTest {
    private val reader = "01:02:03:04:05:06"
    private val car1 = "0A:0B:0C:0D:0E:0F"
    private val car2 = "00:AA:BB:CC:DD:EE"
    @Test fun disabledProfilesNeverMatchAndTriggerSelectsUniqueVehicle() {
        val a = VehicleProfile(DEFAULT_VEHICLE_ID, "Tucson", autoStart = AutoStartConfig(true, car1, "Stereo", reader, "OBD"))
        val b = VehicleProfile(name = "Other", autoStart = AutoStartConfig(true, car2, "Stereo", reader, "OBD"))
        val profiles = VehicleProfiles(listOf(a, b), b.id)
        assertEquals(a, profiles.matchTrigger(car1.lowercase()))
        assertEquals(b, profiles.matchTrigger(car2))
        assertNull(profiles.matchTrigger(reader))
        assertNull(VehicleProfiles(listOf(a.copy(autoStart = a.autoStart.copy(enabled = false)), b), b.id).matchTrigger(car1))
    }
    @Test fun ambiguousTriggersDoNotLaunchAndIncompleteConfigIsInvalid() {
        val auto = AutoStartConfig(true, car1, "Stereo", reader)
        val a = VehicleProfile(DEFAULT_VEHICLE_ID, "A", autoStart = auto)
        val b = VehicleProfile(name = "B", autoStart = auto)
        val profiles = VehicleProfiles(listOf(a, b), a.id)
        assertFalse(uniqueTriggers(profiles.profiles))
        assertNull(profiles.matchTrigger(car1))
        assertThrows(IllegalArgumentException::class.java) { validateAutoStart(a.copy(autoStart = auto.copy(adapterAddress = null))) }
        assertFalse(validBluetoothAddress("bad"))
    }
}
