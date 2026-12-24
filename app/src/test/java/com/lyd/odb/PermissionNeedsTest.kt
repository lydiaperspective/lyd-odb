package com.lyd.odb

import org.junit.Assert.*
import org.junit.Test

class PermissionNeedsTest {
    @Test fun bannerNeededOnlyForMissingAccess() {
        assertFalse(PermissionNeeds(false, false, false).any)
        assertTrue(PermissionNeeds(true, false, false).any)
        assertTrue(PermissionNeeds(false, true, false).any)
        assertTrue(PermissionNeeds(false, false, true).any)
    }
}
