package com.vrec.app.calls

import android.media.AudioManager

/** Why a manual recording can't start, in words the person can act on. */
internal enum class ManualStartProblem(val message: String) {
    RECORDING_OFF("Recording is switched off. Turn it on from Home, then tap Record."),
    ALREADY_RECORDING("This call is already being recorded."),
    NO_CALL("No call to record. Tap Record while a call is connected."),
    APP_CALLS_OFF("Recording of app calls is off. Turn on Record VoIP calls in Settings first."),
    SEVERAL_CALLS("Two calls are active. Tap Record again once only one is left."),
}

internal object ManualStartPolicy {
    /** [liveCalls] counts every connected call, [recordable] those the current settings allow. */
    fun problem(recordingOn: Boolean, capturing: Boolean, liveCalls: Int, recordable: Int): ManualStartProblem? = when {
        !recordingOn -> ManualStartProblem.RECORDING_OFF
        capturing -> ManualStartProblem.ALREADY_RECORDING
        recordable == 1 -> null
        recordable > 1 -> ManualStartProblem.SEVERAL_CALLS
        liveCalls > 0 -> ManualStartProblem.APP_CALLS_OFF
        else -> ManualStartProblem.NO_CALL
    }

    /** The shell never confirmed audio, so nothing is being recorded. */
    fun notConfirmed(helperReady: Boolean): String =
        if (helperReady) "Recording did not start. Tap Record again, or check Recorder health in Settings."
        else "The recording helper isn't connected, so nothing is being recorded. Open VREC to reconnect it."
}

/** Tells a SIM call in progress from an app call or a ringing phone, without any call event. */
internal object LiveCallRecoveryPolicy {
    /** App calls also report off-hook, but only a SIM call puts audio in the cellular call mode. */
    fun isLiveSimCall(offHook: Boolean, audioMode: Int): Boolean =
        offHook && audioMode == AudioManager.MODE_IN_CALL
}
