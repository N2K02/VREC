package com.vrec.app

import com.vrec.app.recording.RecordingService

/** Fail-closed shutdown. Never disconnect the shell while recording or importing. */
internal object VrecQuitSafety {
    fun idle(state: RecordingService.State, shellActive: Boolean, callTracked: Boolean): Boolean =
        state is RecordingService.State.Idle && !shellActive && !callTracked

    /** An unreachable previously authorized helper is not confirmed idle. */
    fun canQuitWithoutHelper(priorAuthorization: Boolean, helperReady: Boolean): Boolean =
        !priorAuthorization && !helperReady

    /** Call after the old transport has stopped; do not rearm on failed activation. */
    fun finishBackendSwitch(
        recordingWasEnabled: Boolean,
        activateBackend: () -> Boolean,
        restoreRecordingPreference: () -> Unit,
        relaunch: () -> Unit,
    ): Boolean {
        if (!activateBackend()) return false
        if (recordingWasEnabled) restoreRecordingPreference()
        relaunch()
        return true
    }

    /** Stages are ordered; failure short-circuits and preserves the ADB connection. */
    suspend fun sequence(
        stopCapture: suspend () -> Boolean,
        importCompleted: suspend () -> Boolean,
        noPendingRecordings: suspend () -> Boolean,
        quitHelper: suspend () -> Boolean,
    ): Boolean = stopCapture() && importCompleted() && noPendingRecordings() && quitHelper()
}
