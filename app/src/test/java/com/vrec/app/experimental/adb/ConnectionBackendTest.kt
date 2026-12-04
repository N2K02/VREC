package com.vrec.app.experimental.adb

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionBackendTest {
    private fun source(file: String): String =
        listOf(File("src/main/java/com/vrec/app", file), File("app/src/main/java/com/vrec/app", file))
            .first { it.isFile }.readText()

    @Test fun unknownOrMissingChoicePreservesAdbAndShizukuRoundTrips() {
        assertEquals(ConnectionBackend.ADB, ConnectionBackend.fromStored(null))
        assertEquals(ConnectionBackend.ADB, ConnectionBackend.fromStored("unknown"))
        ConnectionBackend.entries.forEach { assertEquals(it, ConnectionBackend.fromStored(it.name)) }
    }

    @Test fun setupPersistsTheChoiceBeforeAnyBackendPermissionOrRecovery() {
        val onboarding = source("ui/InitialConnectionChoice.kt")
        assertTrue(onboarding.contains("mutableStateOf(ConnectionBackend.ADB)"))
        assertTrue(onboarding.contains("onContinue(choice)"))
        val flow = source("MainActivity.kt").substringAfter("if (needsBackendChoice)")
            .substringBefore("LaunchedEffect(openAdbSetup)")
        val confirm = flow.indexOf("confirmInitial(quitContext, selection)")
        assertTrue(confirm in 1 until flow.indexOf("requestAdbNetworkAccess()"))
        assertTrue(confirm < flow.indexOf("AdbLifecycle.startBackground"))
        assertTrue(flow.contains("if (selection == ConnectionBackend.ADB)"))
        val guard = source("experimental/adb/AdbLifecycle.kt")
        assertTrue(guard.contains("ConnectionBackend.needsInitialChoice(app)"))
    }

    @Test fun onlyAnExplicitUnifiedChoiceSkipsOnboarding() {
        assertTrue(ConnectionBackend.requiresExplicitChoice(null))
        assertTrue(ConnectionBackend.requiresExplicitChoice("unknown"))
        ConnectionBackend.entries.forEach { assertFalse(ConnectionBackend.requiresExplicitChoice(it.name)) }
        val backend = source("experimental/adb/ConnectionBackend.kt")
            .substringAfter("internal fun needsInitialChoice")
            .substringBefore("internal fun confirmInitial")
        assertTrue(backend.contains("requiresExplicitChoice(preferences(context).getString(KEY, null))"))
        assertFalse(backend.contains("AdbPairing"))
    }

    @Test fun switchingRequestsShutdownWithoutWritingTheSelectionFromTheScreen() {
        val activity = source("MainActivity.kt")
        assertTrue(activity.contains("onBackendChoice = { activity?.requestSafeShutdown(it) }"))
        assertTrue(activity.contains("nextBackend == ConnectionBackend.active"))
        assertTrue(activity.contains("shutdownBusy.compareAndSet(false, true)"))
        assertFalse(activity.contains("pendingBackend"))
    }

    @Test fun shizukuSetupAndRecoveryNeverFallThroughIntoAdb() {
        val foreground = source("experimental/adb/AdbForegroundSetup.kt")
            .substringAfter("suspend fun startOrRepair")
        assertTrue(foreground.indexOf("connectShizuku") in 1 until foreground.indexOf("LocalWirelessAdb.status"))
        assertTrue(foreground.substringBefore("LocalWirelessAdb.status").contains("return if (result.isSuccess)"))
        val recovery = source("experimental/daemon/AdbHelperAutoRecovery.kt")
        val shizuku = recovery.substringAfter("private suspend fun recoverShizuku").substringBefore("private suspend fun attempt")
        assertFalse(shizuku.contains("LocalWirelessAdb"))
        assertFalse(shizuku.contains("recoverOverTcp"))
        assertTrue(shizuku.contains("recoveryAuthorization(app).allowed"))
        assertTrue(shizuku.contains("ShizukuHostAdapter.hasShellAccess()"))
        assertTrue(recovery.contains("if (ConnectionBackend.active == ConnectionBackend.SHIZUKU) return recoverShizuku(app)"))
    }

    @Test fun switchingIsAfterConfirmedQuitAndShellCommandsHaveNoFallback() {
        val activity = source("MainActivity.kt")
        val quit = activity.substringAfter("internal fun requestSafeShutdown").substringBefore("catch (cancelled:")
        assertTrue(quit.indexOf("if (!stopped)") in 1 until quit.indexOf("AdbLifecycle.quit(app)"))
        assertTrue(quit.indexOf("AdbLifecycle.quit(app)") in 1 until quit.indexOf("ConnectionBackend.activateAfterQuit"))
        assertTrue(quit.indexOf("ExperimentalCaptureDaemon.pending(app).isEmpty()") in
            1 until quit.indexOf("ExperimentalCaptureDaemon.quit(app)"))
        assertTrue(quit.indexOf("ConnectionBackend.activateAfterQuit") in 1 until quit.indexOf("backendRelaunch.request()"))
        val transport = source("experimental/adb/AdbTransport.kt").substringAfter("suspend fun exec")
            .substringBefore("suspend fun switchToTcpip")
        assertTrue(transport.contains("ConnectionBackend.ADB -> existing().execVerified"))
        assertTrue(transport.contains("ConnectionBackend.SHIZUKU -> checkNotNull(ShizukuHostAdapter.current())"))
        assertFalse(transport.contains("getOrElse"))
    }
}
