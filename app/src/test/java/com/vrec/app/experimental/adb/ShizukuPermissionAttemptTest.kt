package com.vrec.app.experimental.adb

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShizukuPermissionAttemptTest {
    @Test fun matchingGrantContinuesExactlyOnce() {
        val gate = ShizukuPermissionAttempt()
        val code = checkNotNull(gate.begin())
        assertNull(gate.begin()) // Rapid taps, including from another screen.
        assertNull(gate.complete(code + 1, true))
        assertEquals(true, gate.complete(code, true))
        assertNull(gate.complete(code, true))
        assertNotNull(gate.begin())
    }

    @Test fun denialDoesNotContinueAndAllowsFreshRequest() {
        val gate = ShizukuPermissionAttempt()
        val code = checkNotNull(gate.begin())
        assertEquals(false, gate.complete(code, false))
        val fresh = checkNotNull(gate.begin())
        assertNotEquals(code, fresh)
        assertNull(gate.complete(code, true))
        assertEquals(true, gate.complete(fresh, true))
    }

    @Test fun cancelInvalidatesLateCallbackEvenAfterAnotherRequest() {
        val gate = ShizukuPermissionAttempt()
        val code = checkNotNull(gate.begin())
        gate.cancel()
        assertNull(gate.complete(code, true))
        val fresh = checkNotNull(gate.begin())
        assertNull(gate.complete(code, true))
        assertEquals(true, gate.complete(fresh, true))
    }

    private fun read(relative: String): String {
        val path = "app/src/main/java/com/vrec/app/$relative"
        return listOf(File(path), File("../$path")).first { it.isFile }.readText()
    }

    @Test fun bothGrantButtonsUseProcessOwnedSetupAndQuitCancelsIt() {
        assertTrue(read("MainActivity.kt").contains("ShizukuPermissionSetup.request(context)"))
        assertTrue(read("ui/ShizukuSettingsPage.kt").contains("ShizukuPermissionSetup.request(context)"))
        val setup = read("experimental/adb/ShizukuPermissionSetup.kt")
        assertTrue(setup.indexOf("Shizuku.addRequestPermissionResultListener(listener, callbacks)") in
            0 until setup.indexOf("Shizuku.requestPermission(code)"))
        assertTrue(setup.substringAfter("private fun onResult").contains("continueSetup(app)"))
        assertTrue(setup.contains("AdbForegroundSetup.begin(app, allowShizukuReplacement = false)"))
        assertTrue(read("experimental/adb/AdbForegroundSetup.kt")
            .substringAfter("fun shutdown").contains("ShizukuPermissionSetup.cancel()"))
    }

    @Test fun previouslyAuthorizedInactiveHelperCanStartWithoutRearmingRecordingOrForcingReplacement() {
        val setup = read("experimental/adb/ShizukuPermissionSetup.kt")
        val resume = setup.substringAfter("fun resumeAuthorizedSetup").substringBefore("private fun continueSetup")
        assertTrue(resume.contains("if (!isCurrent(app)) return"))
        assertTrue(resume.contains("if (ExperimentalCaptureDaemon.ready.value) return"))
        assertTrue(resume.contains("ShizukuHostAdapter.hasShellAccess()"))
        assertTrue(resume.contains("continueSetup(app)"))
        assertFalse(resume.contains("recoveryAuthorization"))
        assertFalse(resume.contains("recordingEnabled"))
        val foreground = read("experimental/adb/AdbForegroundSetup.kt")
        assertTrue(foreground.contains("manualRepair = allowShizukuReplacement"))
        val recorder = read("experimental/adb/ExperimentalRecording.kt")
            .substringAfter("fun connectShizuku").substringBefore("fun finishVerifiedAdbSetup")
        assertTrue(recorder.contains("startHelperTyped(app, manualRepair = manualRepair)"))
        assertFalse(recorder.contains("Prefs.setRecordingEnabled"))
    }

    @Test fun serverRestartReopensContinuationButQuitPreventsQueuing() {
        val setup = read("experimental/adb/ShizukuPermissionSetup.kt")
        assertTrue(setup.contains("!AdbPrivilegedApiHelper.startsPaused"))
        assertTrue(setup.contains("val binder = Shizuku.getBinder() ?: return"))
        assertTrue(setup.contains("if (continuedBinder !== binder && AdbForegroundSetup.begin"))
        assertTrue(setup.contains("Shizuku.addBinderDeadListener(binderDead, callbacks)"))
        val status = read("ui/ShizukuStatus.kt")
        assertTrue(status.contains("if (resumeSetup) ShizukuPermissionSetup.resumeAuthorizedSetup(context)"))
        assertTrue(read("ui/ShizukuSettingsPage.kt").contains("rememberShizukuStatus(resumeSetup = true"))
    }

    @Test fun unbindingUsesShizukuDestroyProtocolAndValidatesShellCaller() {
        val service = read("shizuku/ShizukuShellService.kt")
        assertTrue(service.contains("attachInterface(null, DESCRIPTOR)"))
        assertTrue(service.contains("TRANSACTION_DESTROY = 16777115"))
        val destroy = service.substringAfter("if (code == TRANSACTION_DESTROY)")
            .substringBefore("if (code != TRANSACTION_EXEC)")
        assertTrue(destroy.indexOf("data.enforceInterface(DESCRIPTOR)") in
            0 until destroy.indexOf("Process.killProcess(Process.myPid())"))
        assertTrue(destroy.indexOf("getCallingUid() != Process.SHELL_UID") in
            0 until destroy.indexOf("Process.killProcess(Process.myPid())"))
        val session = read("shizuku/ShizukuSession.kt")
        assertTrue(session.contains(".version(2)"))
        assertTrue(session.contains("Shizuku.unbindUserService(args, connection, true)"))
    }
}
