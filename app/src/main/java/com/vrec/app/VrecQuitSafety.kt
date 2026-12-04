package com.vrec.app

import com.vrec.app.recording.RecordingService

/** Fail-closed shutdown. Never disconnect the shell while recording or importing. */
internal object VrecQuitSafety {
    fun idle(state: RecordingService.State, shellActive: Boolean, callTracked: Boolean): Boolean =
        state is RecordingService.State.Idle && !shellActive && !callTracked

    /** An unreachable previously authorized helper is not confirmed idle. */
    fun canQuitWithoutHelper(priorAuthorization: Boolean, helperReady: Boolean): Boolean =
        !priorAuthorization && !helperReady

    /** Keep the preference for the next open even on save failure. Relaunch only after success. */
    fun finishBackendSwitch(
        recordingWasEnabled: Boolean,
        activateBackend: () -> Boolean,
        restoreRecordingPreference: () -> Unit,
        relaunch: () -> Unit,
    ): Boolean {
        val activated = try {
            activateBackend()
        } finally {
            if (recordingWasEnabled) restoreRecordingPreference()
        }
        if (!activated) return false
        relaunch()
        return true
    }

    /** Main-thread only; the foreground Activity claims a switch that completed in the background. */
    class ForegroundRelaunch {
        var pending = false
            private set

        fun request() { pending = true }

        fun dispatch(foreground: Boolean, launch: () -> Unit): Boolean {
            if (!foreground || !pending) return false
            launch()
            pending = false
            return true
        }
    }

    /** Stages are ordered; failure short-circuits and preserves the ADB connection. */
    suspend fun sequence(
        stopCapture: suspend () -> Boolean,
        importCompleted: suspend () -> Boolean,
        noPendingRecordings: suspend () -> Boolean,
        quitHelper: suspend () -> Boolean,
    ): Boolean = stopCapture() && importCompleted() && noPendingRecordings() && quitHelper()
}
