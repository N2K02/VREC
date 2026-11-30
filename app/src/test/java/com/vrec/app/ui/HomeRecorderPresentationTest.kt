package com.vrec.app.ui

import com.vrec.app.experimental.adb.ConnectionBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeRecorderPresentationTest {
    private fun state(
        enabled: Boolean = true,
        ready: Boolean = true,
        paused: Boolean = false,
        recording: Boolean = false,
        starting: Boolean = false,
        saving: Boolean = false,
        setup: Boolean = false,
    ) = HomeRecorderPresentation.resolve(enabled, ready, paused, recording, starting, saving, setup)

    @Test fun liveCaptureTakesPriorityOverSetupAndPermission() {
        assertEquals(HomeRecorderPresentation.State.SAVING, state(paused = true, saving = true, setup = true))
        assertEquals(HomeRecorderPresentation.State.PAUSED, state(paused = true, recording = true))
        assertEquals(HomeRecorderPresentation.State.RECORDING, state(enabled = false, ready = false, recording = true))
        assertTrue(state(starting = true).captureActive)
    }

    @Test fun readinessAndUserChoiceAreDifferent() {
        assertEquals(HomeRecorderPresentation.State.OFF, state(enabled = false))
        assertEquals(HomeRecorderPresentation.State.NEEDS_SETUP, state(ready = false))
        assertEquals(HomeRecorderPresentation.State.READY, state())
        assertEquals(HomeRecorderPresentation.State.SETTING_UP, state(setup = true))
        assertFalse(state(setup = true).captureActive)
    }

    @Test fun onlyPhoneStateBlocksTheRequiredAccessStatus() {
        assertTrue(PermissionDashboardPolicy.requiredForRecording("Phone state"))
        listOf("Call history", "Contacts", "Notifications", "Accessibility", "Call notification access",
            "Floating controls", "Advanced detection").forEach { label ->
            assertFalse(PermissionDashboardPolicy.requiredForRecording(label))
        }
    }

    @Test fun copiedStatusOmitsShizukuFieldsOnAdbAndUsesWhitelistedValues() {
        val adb = connectionStatusSummary("9.0", 37, ConnectionBackend.ADB, true, false, true, true)
        assertEquals("VREC 9.0 · Android API 37\nConnection: ADB\nRecording helper: Ready\nVerified shell: No", adb)
        val shizuku = connectionStatusSummary("9.0", 37, ConnectionBackend.SHIZUKU, false, false, true, false)
        assertEquals("VREC 9.0 · Android API 37\nConnection: Shizuku\nRecording helper: Not ready\n" +
            "Verified shell: No\nShizuku server: Online\nShizuku permission: Not granted", shizuku)
    }
}
