package com.ayushserver.studio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateManagerTest {

    @Test
    fun compareSemverHandlesNewerEqualAndPrereleaseVersions() {
        assertTrue(UpdateManager.compareSemver("v1.2.0", "1.0.0") > 0)
        assertTrue(UpdateManager.compareSemver("2.0.0", "1.9.9") > 0)
        assertEquals(0, UpdateManager.compareSemver("v1.0.0", "1.0.0"))
        assertTrue(UpdateManager.compareSemver("1.0.0", "1.0.1") < 0)
        assertTrue(UpdateManager.compareSemver("1.0.0", "1.0.0-beta") > 0)
    }
}
