package com.vrec.app

import com.vrec.app.recording.RecordingService
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VrecQuitSafetyTest {
    @Test fun unreachablePreviouslyAuthorizedHelperCannotBeTreatedAsIdle() {
        org.junit.Assert.assertFalse(VrecQuitSafety.canQuitWithoutHelper(true, false))
        org.junit.Assert.assertFalse(VrecQuitSafety.canQuitWithoutHelper(false, true))
        org.junit.Assert.assertTrue(VrecQuitSafety.canQuitWithoutHelper(false, false))
    }

    @Test fun activeRecordingAndShellAreNeverEligibleForQuit() {
        assertTrue(VrecQuitSafety.idle(RecordingService.State.Idle, false, false))
        assertFalse(VrecQuitSafety.idle(RecordingService.State.Idle, true, false))
        assertFalse(VrecQuitSafety.idle(RecordingService.State.Idle, false, true))
        assertFalse(VrecQuitSafety.idle(RecordingService.State.Starting, false, false))
        assertFalse(VrecQuitSafety.idle(RecordingService.State.Stopping, false, false))
        assertFalse(VrecQuitSafety.idle(RecordingService.State.Recording("ADB", null, false), false, false))
        assertFalse(VrecQuitSafety.idle(RecordingService.State.Paused("ADB", null, false, 0L), false, false))
    }

    @Test fun shutdownOrdersModeOffImportAndExit() = runBlocking {
        val steps = mutableListOf<String>()
        assertTrue(VrecQuitSafety.sequence(
            { steps += "disable"; true },
            { steps += "import"; true },
            { steps += "confirm no pending"; true },
            { steps += "exit"; true },
        ))
        assertEquals(listOf("disable", "import", "confirm no pending", "exit"), steps)
    }

    @Test fun backendSwitchPreservesPriorRecordingSettingOnlyAfterActivation() {
        for (wasEnabled in listOf(false, true)) {
            for (activated in listOf(false, true)) {
                val steps = mutableListOf<String>()
                assertEquals(activated, VrecQuitSafety.finishBackendSwitch(
                    recordingWasEnabled = wasEnabled,
                    activateBackend = { steps += "activate"; activated },
                    restoreRecordingPreference = { steps += "restore" },
                    relaunch = { steps += "relaunch" },
                ))
                assertEquals(
                    when {
                        !activated && wasEnabled -> listOf("activate", "restore")
                        !activated -> listOf("activate")
                        wasEnabled -> listOf("activate", "restore", "relaunch")
                        else -> listOf("activate", "relaunch")
                    },
                    steps,
                )
            }
        }
    }

    @Test fun backendRelaunchWaitsForForegroundAndOnlyRunsOnce() {
        val gate = VrecQuitSafety.ForegroundRelaunch()
        var launches = 0
        assertFalse(gate.dispatch(true) { launches++ })
        gate.request()
        assertFalse(gate.dispatch(false) { launches++ })
        assertTrue(gate.pending)
        assertEquals(0, launches)
        assertTrue(gate.dispatch(true) { launches++ })
        assertFalse(gate.dispatch(true) { launches++ })
        assertEquals(1, launches)
    }

    @Test fun failedRelaunchCanBeRetriedOnNextForeground() {
        val gate = VrecQuitSafety.ForegroundRelaunch()
        gate.request()
        try {
            gate.dispatch(true) { error("launch blocked") }
            error("Expected launch to fail")
        } catch (failure: IllegalStateException) {
            assertEquals("launch blocked", failure.message)
        }
        assertTrue(gate.pending)
        assertTrue(gate.dispatch(true) {})
    }

    @Test fun failureDoesNotDisconnectOrProceedToLaterStages() = runBlocking {
        for (failedStage in listOf("disable", "import", "confirm no pending", "exit")) {
            val steps = mutableListOf<String>()
            assertFalse(VrecQuitSafety.sequence(
                { steps += "disable"; failedStage != "disable" },
                { steps += "import"; failedStage != "import" },
                { steps += "confirm no pending"; failedStage != "confirm no pending" },
                { steps += "exit"; failedStage != "exit" },
            ))
            val expected = listOf("disable", "import", "confirm no pending", "exit").take(
                listOf("disable", "import", "confirm no pending", "exit").indexOf(failedStage) + 1)
            assertEquals(expected, steps)
        }
    }
}
