package com.vrec.app.experimental.adb

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbUiRecoveryContractTest {
    private fun source(path: String): String =
        listOf(File(path), File("../$path")).firstOrNull { it.isFile }?.readText()
            ?: error("Missing $path")

    @Test fun navigatingHomeDoesNotLaunchSetupOrWirelessDiscovery() {
        val home = source("app/src/main/java/com/vrec/app/MainActivity.kt")
            .substringAfter("private fun HomeScreen(")
            .substringBefore("private fun RecordingMasterCard(")
        val card = source("app/src/main/java/com/vrec/app/ui/LocalAdbHomeCard.kt")
        assertFalse(home.contains("AdbPrivilegedApiHelper.checkHealth(context)"))
        assertFalse(home.contains("ExperimentalRecording.refreshConnectionStatus()"))
        assertFalse(card.contains("LocalAdbMiddleware.setup(context, userInitiated = false)"))
        assertTrue(card.contains("AdbForegroundSetup.begin(context)"))
        val foreground = source("app/src/main/java/com/vrec/app/experimental/adb/AdbForegroundSetup.kt")
        assertTrue(foreground.contains("AdbLifecycle.coordinateSetup {"))
    }

    @Test fun foregroundAndBackgroundRecoveryShareCoordinator() {
        val lifecycle = source("app/src/main/java/com/vrec/app/experimental/adb/AdbLifecycle.kt")
        val wireless = source("app/src/main/java/com/vrec/app/experimental/adb/LocalWirelessAdb.kt")
        val transport = source("app/src/main/java/com/vrec/app/experimental/adb/AdbTransport.kt")
        assertTrue(lifecycle.contains("transportMutex.withLock { block() }"))
        assertTrue(lifecycle.contains("recoveryMutex.withLock {"))
        assertTrue(wireless.contains("SharedAdbHostAdapter.core(app)"))
        assertTrue(wireless.contains("adb.state.collect"))
        assertTrue(transport.contains("SharedAdbHostAdapter.current()"))
        assertFalse(wireless.contains("NsdManager"))
    }

    @Test fun tcpSwitchIsDefaultWithUserOptOutAndNetworkWarning() {
        val ui = source("app/src/main/java/com/vrec/app/ui/WirelessAdbSetupCard.kt")
        val choices = source("app/src/main/java/com/vrec/app/experimental/adb/AdbUserChoices.kt")
        val adapter = source("app/src/main/java/com/vrec/app/experimental/adb/SharedAdbHostAdapter.kt")
        val wireless = source("app/src/main/java/com/vrec/app/experimental/adb/LocalWirelessAdb.kt")
        assertTrue(choices.contains("getBoolean(TCP_MODE, true)"))
        assertTrue(adapter.contains("AdbOption.TCP_5555 -> AdbUserChoices.tcpMode(app)"))
        val settings = source("app/src/main/java/com/vrec/app/ui/SettingsScreen.kt")
        assertTrue(settings.contains("""Option(AdbOption.TCP_5555, "Keep ADB without Wi-Fi (TCP/5555)","""))
        assertTrue(settings.contains("TCP/5555 may be reachable from your network"))
        assertTrue(settings.contains("SharedAdbHostAdapter.core(context).setOption(option, enabled)"))
        assertFalse(ui.contains("AdbPageLifecycle("))
        assertTrue(wireless.contains("CallMonitor.hasLiveCall()"))
        assertFalse(ui.contains("Enter pairing code"))
    }

    @Test fun detachedHelperDoesNotFalselyShowVerifiedShellUid() {
        val dashboard = source("app/src/main/java/com/vrec/app/ui/AdbDashboard.kt")
        assertTrue(dashboard.contains("if (verified) \"2000\" else \"Detached\""))
        assertTrue(dashboard.contains("val allReady = healthy && recordingOn && !busy"))
    }
}
