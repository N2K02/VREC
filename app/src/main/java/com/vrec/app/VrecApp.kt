package com.vrec.app

import android.app.Application
import android.os.Build
import com.vrec.app.update.AppUpdater
import java.io.File

class VrecApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Transcripts are written in a process of their own. It must not start a second ADB
        // connection, updater or recorder next to the ones the main process looks after.
        if (inTranscriptProcess()) return
        com.vrec.app.experimental.adb.ConnectionBackend.initialize(this)
        // Initialize diagnostics before updater, ADB discovery and recovery can emit events.
        Log.initialize(this)
        AppUpdater.init(this, repo = "N2K02/VREC", appName = "VREC")
        // Storage retention is independent of privileged ADB and never starts a recorder.
        if (!com.vrec.app.experimental.adb.AdbUserChoices.manuallyStopped(this)) {
            com.vrec.app.recording.RecordingCleanupWorker.schedule(this)
        }
        // Do not start recovery from Application.onCreate: Android creates the
        // process BEFORE delivering BOOT_COMPLETED, so that would ignore the
        // Start on boot switch. Activity, boot receiver, and enabled watchdog
        // jobs own their respective entry points. Deliberate Quit remains
        // persistent until the user opens the Activity.
        // AdbUserChoices.manuallyStopped(this) is checked at those entry points.
    }

    private fun inTranscriptProcess(): Boolean {
        val name = if (Build.VERSION.SDK_INT >= 28) getProcessName()
            else runCatching { File("/proc/self/cmdline").readText().trim('\u0000', ' ') }.getOrDefault("")
        return name.endsWith(":transcribe")
    }
}
