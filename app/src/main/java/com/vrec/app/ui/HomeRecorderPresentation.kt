package com.vrec.app.ui

/** Setup state must not look like recording, and live capture always wins over setup. */
internal object HomeRecorderPresentation {
    enum class State(val label: String, val captureActive: Boolean = false) {
        SAVING("Saving recording…", true),
        PAUSED("Recording paused", true),
        RECORDING("Recording now", true),
        STARTING("Starting recording…", true),
        SETTING_UP("Preparing the recording helper…"),
        OFF("Off"),
        NEEDS_SETUP("Connection needs setup"),
        READY("Ready to record"),
    }

    fun resolve(
        enabled: Boolean,
        ready: Boolean,
        paused: Boolean,
        recording: Boolean,
        starting: Boolean,
        saving: Boolean,
        setupInProgress: Boolean,
    ): State = when {
        saving -> State.SAVING
        paused -> State.PAUSED
        recording -> State.RECORDING
        starting -> State.STARTING
        setupInProgress -> State.SETTING_UP
        !enabled -> State.OFF
        !ready -> State.NEEDS_SETUP
        else -> State.READY
    }
}
