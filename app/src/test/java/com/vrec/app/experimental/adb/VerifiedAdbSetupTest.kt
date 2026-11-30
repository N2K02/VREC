package com.vrec.app.experimental.adb

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VerifiedAdbSetupTest {
    private fun permits(
        confirmed: Boolean = true,
        adb: Boolean = true,
        stopped: Boolean = false,
        busy: Boolean = false,
        disabled: Boolean = false,
        authorized: Boolean = false,
        recording: Boolean = false,
        explicit: Boolean = false,
    ) = VerifiedAdbSetupPolicy.permits(confirmed, adb, stopped, busy, disabled, authorized, recording, explicit)

    private fun source(path: String): String =
        listOf(File("src/main/java/com/vrec/app", path), File("app/src/main/java/com/vrec/app", path))
            .first { it.isFile }.readText()

    @Test fun firstVerifiedConnectionSetsUpHelperWithoutEnablingRecording() {
        assertTrue(permits())
        assertTrue(permits(recording = true))
        assertFalse(permits(authorized = true, recording = false))
        assertTrue(permits(authorized = true, recording = true))
    }

    @Test fun onlyConfirmedAdbCanStartAndStopAndBusyAndDisconnectAreRespected() {
        assertFalse(permits(confirmed = false, recording = true))
        assertFalse(permits(adb = false, recording = true))
        assertFalse(permits(stopped = true, recording = true))
        assertFalse(permits(busy = true, recording = true))
        assertFalse(permits(disabled = true, recording = true))
    }

    @Test fun explicitRetryCanFinishSetupButNeverBypassChoiceQuitOrSerialization() {
        assertTrue(permits(disabled = true, explicit = true))
        assertTrue(permits(authorized = true, explicit = true))
        assertFalse(permits(adb = false, explicit = true))
        assertFalse(permits(confirmed = false, explicit = true))
        assertFalse(permits(stopped = true, explicit = true))
        assertFalse(permits(busy = true, explicit = true))
    }

    @Test fun explicitSetupExpiresAndIsConsumedOnlyOnceOrClearedByStop() {
        val window = AdbExplicitSetupWindow()
        assertFalse(window.consume(1))
        window.open(1)
        assertTrue(window.consume(120_000))
        assertFalse(window.consume(120_000))
        window.open(2)
        assertFalse(window.consume(120_002))
        window.open(120_003)
        window.clear()
        assertFalse(window.consume(120_004))
    }

    @Test fun automaticWirelessRestoreDoesNotCreateExplicitSetupIntent() {
        val restore = source("experimental/adb/AdbSelfRecovery.kt").substringAfter("fun restoreWireless")
        assertTrue(restore.contains("LocalWirelessAdb.retryAutomatically(app)"))
        val automatic = source("experimental/adb/LocalWirelessAdb.kt").substringAfter("fun retryAutomatically")
            .substringBefore("fun promoteVerifiedShellToTcp")
        assertTrue(automatic.contains("adb.retry(auto = true)"))
        assertFalse(automatic.contains("userInitiated = true"))
    }

    @Test fun permissionResultResumesOnlyTheMatchingLiveAdbGrant() {
        val callback = source("MainActivity.kt").substringAfter("override fun onRequestPermissionsResult")
            .substringBefore("override fun onNewIntent")
        val begin = callback.indexOf("AdbForegroundSetup.begin(this)")
        assertTrue(callback.indexOf("requestCode != REQUEST_ADB_LOCAL_NETWORK") in 1 until begin)
        assertTrue(callback.indexOf("ConnectionBackend.active != ConnectionBackend.ADB") in 1 until begin)
        assertTrue(callback.indexOf("ConnectionBackend.needsInitialChoice(this)") in 1 until begin)
        assertTrue(callback.indexOf("grantResults.getOrNull(permissionIndex) == PackageManager.PERMISSION_GRANTED") in 1 until begin)
        assertTrue(callback.indexOf("AdbNetworkAccess.granted(this)") in 1 until begin)
    }

    @Test fun neitherAccessibilityNorPairingCanBypassTheBackendChooser() {
        val facade = source("experimental/adb/LocalWirelessAdb.kt")
        val eligibility = facade.substringAfter("fun canUseAdb").substringBefore("fun pair")
        assertTrue(eligibility.contains("!ConnectionBackend.needsInitialChoice(context)"))
        assertTrue(eligibility.contains("ConnectionBackend.active == ConnectionBackend.ADB"))
        assertTrue(facade.substringAfter("fun start(").substringBefore("fun canUseAdb").contains("if (!canUseAdb(app)) return"))
        assertTrue(facade.substringAfter("fun pair(").substringBefore("fun retry(").contains("if (!canUseAdb(app)) return"))
        assertTrue(source("calls/VrecAccessibilityService.kt").substringAfter("fun tryPairingFromSettingsWindow")
            .substringBefore("val root").contains("if (!LocalWirelessAdb.canUseAdb(this)) return false"))
    }

    @Test fun onlyTheFinalLiveShellHookBootstrapsTheRecorder() {
        val host = source("experimental/adb/SharedAdbHostAdapter.kt").substringAfter("override suspend fun onVerifiedShell")
            .substringBefore("override suspend fun onRestoreAfterRestartChanged")
        assertTrue(host.indexOf("AdbLifecycle.coordinateSetup") in 1 until host.indexOf("finishVerifiedAdbSetup("))
        val finish = source("experimental/adb/ExperimentalRecording.kt").substringAfter("fun finishVerifiedAdbSetup")
            .substringBefore("suspend fun connect(")
        val start = finish.indexOf("startHelperTyped(app, manualRepair = false)")
        assertTrue(finish.indexOf("verifyShellUid()") in 1 until start)
        assertTrue(finish.indexOf("!shell.connected") in 1 until start)
        assertTrue(finish.indexOf("AdbPrivilegedApiHelper.reconnect(app)") in 1 until start)
        assertTrue(finish.indexOf("rememberVerifiedTcp(app)") > start)
        assertFalse(finish.contains("Prefs.setRecordingEnabled"))
    }
}
