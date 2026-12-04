package com.vrec.app.ui

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Home routes to one Connection page with full ADB setup. */
class AdbHomeNavigationContractTest {
    private fun read(path: String): String =
        listOf(File(path), File("../$path")).firstOrNull { it.isFile }?.readText()
            ?: error("Missing $path")

    @Test fun settingsKeepsAdbPreferencesWithoutDuplicateDiagnostics() {
        val settings = read("app/src/main/java/com/vrec/app/ui/SettingsScreen.kt")
        assertFalse(settings.contains("AdbSetupProgressCard("))
        assertFalse(settings.contains("ExperimentalRecorderCard()"))
        assertFalse(settings.contains("TelecomAdbInstructionCard("))
        assertTrue(settings.contains("VrecAdbOptions("))
        assertFalse(settings.contains("AdbConnectionSettingsPage("))
        assertFalse(settings.contains("AdbPageLifecycle("))
        assertTrue(settings.contains("SharedAdbHostAdapter.session.collectAsState()"))
        val pairing = read("app/src/main/java/com/vrec/app/ui/WirelessAdbSetupCard.kt")
        assertFalse(pairing.contains("AdbPageLifecycle("))
        assertFalse(pairing.contains("AdbHomeSetupPage("))
        assertFalse(pairing.contains("SharedAdbHostAdapter.core("))
        assertTrue(pairing.contains("onClick = { LocalWirelessAdb.openSettings(context) }"))
        val resilience = read("app/src/main/java/com/vrec/app/experimental/adb/ConnectionResilienceCard.kt")
        val resumeEffect = resilience.substringAfter("LaunchedEffect(resumeTick)").substringBefore("Card(")
        assertFalse(resumeEffect.contains("readPairing("))
        assertFalse(resumeEffect.contains("refreshPairing("))
        assertTrue(resilience.contains("ConnectionResilience.pairingStatus.collectAsState()"))
        assertTrue(resilience.contains("Refresh pairing status"))
        assertFalse(settings.contains("AdbDiagnosticsPage(shared)"))
        assertFalse(settings.contains("onSectionChange(\"Experimental\")"))
        assertFalse(settings.contains("SettingCard(\"Enhanced SIM capture source\")"))
    }

    @Test fun homeRoutesToConnectionWithExpandableDirections() {
        val source = read("app/src/main/java/com/vrec/app/MainActivity.kt")
        val home = source.substringAfter("private fun HomeScreen(")
            .substringBefore("private fun RecordingMasterCard(")
        assertTrue(home.contains("onManageConnection()"))
        assertTrue(read("app/src/main/java/com/vrec/app/ui/SettingsScreen.kt").contains("LocalAdbHomeCard("))
        assertFalse(home.contains("onOpenExperimental"))
        assertTrue(source.contains("onOpenRecordings = { navigateTo(Screen.RECORDINGS) }"))
        val card = read("app/src/main/java/com/vrec/app/ui/LocalAdbHomeCard.kt")
        assertTrue(card.contains("AdbForegroundSetup.begin(context)"))
        val foreground = read("app/src/main/java/com/vrec/app/experimental/adb/AdbForegroundSetup.kt")
        assertTrue(foreground.contains("LocalAdbMiddleware.setup(app, userInitiated = true)"))
        assertFalse(card.contains("LocalWirelessAdb.start(context)"))
        assertTrue(foreground.contains("ExperimentalRecording.tcpPortListening()"))
        assertTrue(card.contains("WirelessAdbSetupCard()"))
        assertTrue(card.contains("instructionsExpanded = !instructionsExpanded"))
        assertTrue(card.contains("USB host instructions (when Wireless debugging is unavailable)"))
        assertTrue(card.contains("Text(\"USB debugging\""))
        assertTrue(card.contains("needsUsbBootstrap"))
        assertTrue(card.contains("First complete the external USB bootstrap steps"))
        assertFalse(card.contains("One-time USB setup"))
        assertTrue(card.contains("Wireless debugging"))
    }

    @Test fun verifiedUidAndHelperAreDistinctSignals() {
        val home = read("app/src/main/java/com/vrec/app/MainActivity.kt")
        assertFalse(home.contains("AdbPrivilegedApiHelper.checkHealth(context)"))
        val quick = read("app/src/main/java/com/vrec/app/ui/LocalAdbHomeCard.kt")
        assertTrue(quick.contains("helperReady && helperState == AdbPrivilegedApiHelper.State.RUNNING"))
        assertTrue(quick.contains("adbState.shellUid == 2000"))
        assertTrue(quick.contains("AdbUidBadge(badge, needsUsbBootstrap)"))
        assertTrue(quick.contains("Vrec call recording helper"))
    }

    @Test fun monitoringCannotReopenManualRetryPrompt() {
        val monitor = read("app/src/main/java/com/vrec/app/calls/CallMonitor.kt")
        assertTrue(monitor.contains("LocalAdbMiddleware.setup(appContext)"))
        val middleware = read("app/src/main/java/com/vrec/app/experimental/adb/LocalAdbMiddleware.kt")
        assertTrue(middleware.contains("userInitiated: Boolean = false"))
        assertTrue(middleware.contains("ExperimentalRecording.awaitingManualRetry"))
        assertTrue(middleware.contains("ExperimentalRecording.connect(app, automatic = !userInitiated)"))
        val controller = read("app/src/main/java/com/vrec/app/experimental/adb/ExperimentalRecording.kt")
        assertTrue(controller.contains("withTimeout(15_000L)"))
        assertFalse(controller.contains("Settings.Global.ADB_ENABLED"))
        assertFalse(controller.contains("usbDebuggingFlag("))
        assertTrue(middleware.contains("Log.i(\"ADB setup: localhost TCP/5555 missing"))
        assertFalse(middleware.contains("ENABLE_USB_DEBUGGING"))
        val recovery = read("app/src/main/java/com/vrec/app/experimental/daemon/AdbHelperAutoRecovery.kt")
        assertFalse(recovery.contains("usbDebuggingFlag("))
        assertTrue(controller.contains("awaitingManualRetry = true"))
        val helper = read("app/src/main/java/com/vrec/app/experimental/daemon/AdbPrivilegedApiHelper.kt")
        val flow = read("app/src/main/java/com/vrec/app/experimental/daemon/AdbHelperStartFlow.kt")
        assertTrue(helper.contains("AdbPermissionBootstrap.grantEligible(app)"))
        // Transport UID verification precedes the helper's independent live UID
        // check, which happens before any optional permission grants.
        val connectBody = controller.substringAfter("suspend fun connect(context: Context")
        assertTrue(connectBody.indexOf("verifyShellUid()") in
            0 until connectBody.indexOf("startHelperTyped(context, manualRepair = !automatic)"))
        assertTrue(flow.indexOf("steps.verifyUid2000()") in
            0 until flow.indexOf("steps.configurePermissions()"))
        assertTrue(controller.contains("if (uid != 2000) throw AdbConnectionException(AdbFailure.PERMISSION_DENIED"))
    }
}
