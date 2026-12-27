package com.vrec.app.experimental.adb

import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.vrec.app.Log
import com.vrec.app.experimental.daemon.AdbPrivilegedApiHelper
import com.vrec.app.experimental.daemon.ExperimentalCaptureDaemon
import rikka.shizuku.Shizuku

/** Process-owned so leaving a screen or rotating cannot lose the permission continuation. */
internal object ShizukuPermissionSetup {
    private val attempt = ShizukuPermissionAttempt()
    private val callbacks = Handler(Looper.getMainLooper())
    private var continuedBinder: IBinder? = null
    private var resultListener: Shizuku.OnRequestPermissionResultListener? = null
    private val binderDead = Shizuku.OnBinderDeadListener { cancel() }

    private fun isCurrent(app: Context): Boolean =
        !AdbLifecycle.quitting && !AdbPrivilegedApiHelper.startsPaused &&
            !AdbUserChoices.manuallyStopped(app) &&
            !ConnectionBackend.needsInitialChoice(app) &&
            ConnectionBackend.active == ConnectionBackend.SHIZUKU

    /** Existing authorization (including upgrades) does not show a new dialog. */
    @Synchronized fun resumeAuthorizedSetup(context: Context) {
        val app = context.applicationContext
        if (!isCurrent(app)) return
        // A previous successful setup persists across Quit or a backend switch.
        // It is not evidence that the detached recorder is still running.
        if (ExperimentalCaptureDaemon.ready.value) return
        if (ShizukuHostAdapter.hasShellAccess()) {
            continueSetup(app)
        } else {
            continuedBinder = null
        }
    }

    private fun continueSetup(app: Context) {
        // A new server Binder may arrive while the app is on another screen.
        val binder = Shizuku.getBinder() ?: return
        if (continuedBinder !== binder && AdbForegroundSetup.begin(app, allowShizukuReplacement = false)) {
            continuedBinder = binder
        }
    }

    @Synchronized fun request(context: Context) {
        val app = context.applicationContext
        if (!isCurrent(app)) return
        // The status card can lag behind a grant in the manager.
        if (ShizukuHostAdapter.hasShellAccess()) {
            continueSetup(app)
            return
        }
        val code = attempt.begin() ?: return
        continuedBinder = null
        val listener = Shizuku.OnRequestPermissionResultListener { requestCode, result ->
            onResult(app, requestCode, result)
        }
        resultListener = listener
        try {
            Shizuku.addRequestPermissionResultListener(listener, callbacks)
            Shizuku.addBinderDeadListener(binderDead, callbacks)
            Shizuku.requestPermission(code)
        } catch (error: Exception) {
            cancel()
            Log.w("VREC Shizuku permission request failed", error)
            LocalAdbMiddleware.message.value = "Could not request Shizuku access. Check the server and retry."
            LocalAdbMiddleware.lastSetupFailed.value = true
        }
    }

    @Synchronized private fun onResult(app: Context, requestCode: Int, result: Int) {
        val granted = attempt.complete(requestCode, result == PackageManager.PERMISSION_GRANTED) ?: return
        clearRequest()
        if (granted && isCurrent(app)) {
            // Treat Allow as explicit setup, not watchdog recovery (which requires a previous
            // successful setup). The shared entry point verifies live shell access and starts
            // the actual recorder, not just the Shizuku user-service connection.
            continueSetup(app)
        }
    }

    @Synchronized fun cancel() {
        continuedBinder = null
        clearRequest()
    }

    private fun clearRequest() {
        attempt.cancel()
        val listener = resultListener ?: return
        resultListener = null
        Shizuku.removeRequestPermissionResultListener(listener)
        Shizuku.removeBinderDeadListener(binderDead)
    }
}
