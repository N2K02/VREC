package com.vrec.app.calls

import android.media.AudioManager
import com.vrec.app.experimental.daemon.ManualCaptureIdentityPolicy
import com.vrec.app.recording.CallDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ManualStartPolicyTest {
    private fun problem(on: Boolean = true, capturing: Boolean = false, live: Int = 1, recordable: Int = 1) =
        ManualStartPolicy.problem(on, capturing, live, recordable)

    @Test fun oneRecordableCallStarts() {
        assertNull(problem())
        // An app call that settings leave out doesn't get in the way of the SIM call.
        assertNull(problem(live = 2, recordable = 1))
    }

    @Test fun eachRefusalNamesItsRealReason() {
        assertEquals(ManualStartProblem.RECORDING_OFF, problem(on = false))
        assertEquals(ManualStartProblem.ALREADY_RECORDING, problem(capturing = true))
        assertEquals(ManualStartProblem.NO_CALL, problem(live = 0, recordable = 0))
        assertEquals(ManualStartProblem.APP_CALLS_OFF, problem(live = 1, recordable = 0))
        assertEquals(ManualStartProblem.SEVERAL_CALLS, problem(live = 2, recordable = 2))
    }

    @Test fun anUnconfirmedStartNeverSoundsLikeARecording() {
        assertTrue(ManualStartPolicy.notConfirmed(false).contains("nothing is being recorded"))
        assertTrue(ManualStartPolicy.notConfirmed(true).contains("did not start"))
    }

    @Test fun onlyAConnectedSimCallIsRecovered() {
        assertTrue(LiveCallRecoveryPolicy.isLiveSimCall(true, AudioManager.MODE_IN_CALL))
        assertFalse(LiveCallRecoveryPolicy.isLiveSimCall(true, AudioManager.MODE_IN_COMMUNICATION))
        assertFalse(LiveCallRecoveryPolicy.isLiveSimCall(true, AudioManager.MODE_RINGTONE))
        assertFalse(LiveCallRecoveryPolicy.isLiveSimCall(false, AudioManager.MODE_IN_CALL))
        assertFalse(LiveCallRecoveryPolicy.isLiveSimCall(false, AudioManager.MODE_NORMAL))
    }

    @Test fun recoveredCallTakesItsDirectionFromTheShellAndNeverFromAnAppCall() {
        assertEquals(CallDirection.INCOMING, ManualCaptureIdentityPolicy.simDirection("vrec_rec_1793295000000_in.dat"))
        assertEquals(CallDirection.OUTGOING, ManualCaptureIdentityPolicy.simDirection("vrec_rec_1793295000000_out.dat"))
        assertNull(ManualCaptureIdentityPolicy.simDirection("vrec_rec_1793295000000_voip-com.whatsapp.dat"))
        assertNull(ManualCaptureIdentityPolicy.simDirection("something.dat"))
    }

    @Test fun openingTheAppAndTappingRecordBothLookForACallInProgress() {
        fun read(path: String) = listOf(File("app/src/main/java/com/vrec/app/$path"), File("src/main/java/com/vrec/app/$path"))
            .first { it.isFile }.readText()
        assertTrue(read("MainActivity.kt").substringAfter("override fun onResume()").substringBefore("override fun onPause()")
            .contains("CallMonitor.recoverLiveSimCall(this)"))
        val monitor = read("calls/CallMonitor.kt")
        assertTrue(monitor.substringAfter("private fun requestManualSegment").substringBefore("fun manualStart")
            .contains("recoverLiveSimCall(app)"))
        // Finding a call must never start a recording by itself.
        val recover = monitor.substringAfter("fun recoverLiveSimCall").substringBefore("private fun requestManualSegment")
        assertTrue(recover.contains("autoAttempted.add(session.id)"))
        assertFalse(recover.contains("startCurrentCall"))
    }
}
