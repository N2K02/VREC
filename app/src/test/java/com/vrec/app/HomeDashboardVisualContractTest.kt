package com.vrec.app

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source contracts protect the existing Home actions during presentation-only
 * redesigns. Actual contrast/layout still require device screenshot review.
 */
class HomeDashboardVisualContractTest {
    private fun read(path: String): String = listOf(
        File(path), File("../$path"),
    ).firstOrNull { it.isFile }?.readText() ?: error("Missing $path")

    @Test fun recordingSwitchStillUsesTheOriginalRecordingCoordinator() {
        val main = read("app/src/main/java/com/vrec/app/MainActivity.kt")
        assertTrue(main.contains("Switch("))
        assertTrue(main.contains("checked = enabled,"))
        assertTrue(main.contains("onCheckedChange = onEnabledChange,"))
        assertTrue(main.contains("enabled = RecordingTransportPresentation.canChangeMasterToggle(state, shellActive)"))
        assertTrue(main.contains("CallMonitor.setRecordingEnabled(context, enabled)"))
        assertTrue(main.contains("recordingEnabled = enabled"))
        assertFalse(main.contains("RadioButton(selected = enabled"))
        assertTrue(main.contains("RecordingMasterCard("))
        assertTrue(main.contains("enabled = recordingEnabled,"))
        assertTrue(main.contains("shellActive = enhancedActive,"))
        assertTrue(main.contains("onOpenRecordings = { navigateTo(Screen.RECORDINGS) }"))
    }

    @Test fun homeCardsShareDistinctSurfacesAndReadableMetricColumns() {
        val main = read("app/src/main/java/com/vrec/app/MainActivity.kt")
        val adb = read("app/src/main/java/com/vrec/app/ui/AdbDashboard.kt")
        val access = read("app/src/main/java/com/vrec/app/ui/PermissionDashboardCard.kt")
        val setup = read("app/src/main/java/com/vrec/app/ui/LocalAdbHomeCard.kt")
        val palette = read("app/src/main/java/com/vrec/app/ui/HomePanelStyle.kt")
        assertTrue(palette.contains("scheme.surfaceContainerLow"))
        assertTrue(palette.contains("scheme.surfaceContainerHigh"))
        assertTrue(palette.contains("scheme.outlineVariant"))
        assertTrue(main.contains("N2K02DashboardMetricGrid("))
        assertTrue(main.contains("stats.hasUnknownDuration"))
        assertTrue(palette.contains("BorderStroke(1.dp, stroke)"))
        assertTrue(main.contains("HomePanelStyle.border(highlight = enabled)") ||
            main.contains("HomePanelStyle.border(highlight = ready && enabled)"))
        assertTrue(adb.contains("FlowRow("))
        assertTrue(adb.contains("contentDescription = "))
        assertTrue(access.contains("HomePanelStyle.border()"))
        assertTrue(setup.contains("HomePanelStyle.border()"))
        assertTrue(access.contains("items.chunked(permissionColumns)"))
        assertTrue(access.contains("LocalDensity.current.fontScale >= 1.3f"))
        assertTrue(access.contains("Optional features"))
        assertTrue(adb.contains("Stat(\"Connection\""))
        assertTrue(adb.contains("Stat(\"Shell UID\""))
    }

    @Test fun compactHomeKeepsActionsAndMakesPortDetailsExpandable() {
        val main = read("app/src/main/java/com/vrec/app/MainActivity.kt")
        val adb = read("app/src/main/java/com/vrec/app/ui/AdbDashboard.kt")
        val setup = read("app/src/main/java/com/vrec/app/ui/LocalAdbHomeCard.kt")
        assertTrue(main.contains("RecordingMasterCard("))
        assertTrue(main.contains("ManualRecordingCard("))
        assertTrue(main.contains("Enable call recording"))
        assertTrue(main.contains("subtitle = status.label"))
        val compactManual = main.substringAfter("private fun ManualRecordingCard(")
            .substringBefore("/** Live capture:")
        assertTrue(compactManual.contains("modifier = Modifier.weight(1f)"))
        assertTrue(compactManual.contains("FilledTonalButton("))
        assertFalse(compactManual.contains("modifier = Modifier.fillMaxWidth(),\\n            ) {"))

        assertTrue(main.contains("onEnabledChange = { enabled ->"))
        assertTrue(adb.contains("Text(\"Start\")"))
        assertTrue(adb.contains("Text(\"Stop\")"))
        assertTrue(adb.contains("Text(\"Restart\")"))
        assertTrue(adb.contains("Stat(\"Shell UID\""))
        // The Home port detail card is intentionally removed; status remains in AdbDashboard.
        assertFalse(setup.contains("ADB connection ports"))
        assertFalse(setup.contains("portsExpanded"))
        assertTrue(adb.contains("Stat(\"Connection\""))
        assertTrue(adb.contains("Stat(\"Shell UID\""))
    }

    @Test fun manualCaptureAndADBOnlyLiveTransportRemainVisible() {
        val main = read("app/src/main/java/com/vrec/app/MainActivity.kt")
        val transport = read("app/src/main/java/com/vrec/app/LiveRecordingTransport.kt")
        val coordinator = read("app/src/main/java/com/vrec/app/calls/CallMonitor.kt")
        val helper = read("app/src/main/java/com/vrec/app/experimental/daemon/ExperimentalCaptureDaemon.kt")
        assertTrue(main.contains("ManualRecordingCard("))
        assertTrue(main.contains("Text(\"Record manually\""))
        assertTrue(main.contains("val manualCallAvailable by CallMonitor.manualCallAvailable.collectAsState()"))
        assertTrue(main.contains("if (enhancedActive) {"))
        assertTrue(main.contains("recordingState !is RecordingService.State.Idle || shellActive"))
        assertTrue(transport.contains("val shellPaused by AdbFallbackNotice.enhancedPaused.collectAsState()"))
        assertTrue(transport.contains("if (paused) 'R' else 'P'"))
        assertTrue(coordinator.contains("(!it.isVoip || Prefs.recordVoip(app))"))
        assertTrue(coordinator.contains("ExperimentalCaptureDaemon.startCurrentCall(app)"))
        assertTrue(helper.contains("suspend fun startCurrentCall("))
        assertTrue(coordinator.contains("verifyVoipShellCapture("))
        assertFalse(main.contains("ManualRecordButton("))
    }

    @Test fun sharedDashboardPreservesThemeAndAccessibleLibraryControls() {
        val theme = read("app/src/main/java/com/vrec/app/ui/theme/Theme.kt")
        val list = read("app/src/main/java/com/vrec/app/ui/RecordingsList.kt")
        val badges = read("app/src/main/java/com/vrec/app/ui/RecordingMetadataBadges.kt")
        val settings = read("app/src/main/java/com/vrec/app/ui/SettingsScreen.kt")
        val release = read(".github/scripts/release-check.sh")
        val updater = read("app/src/main/java/com/vrec/app/LiveUpdater.kt")
        assertFalse(updater.contains("UpdateAutoInstallGuard"))
        assertTrue(theme.contains("N2K02Theme(darkTheme = darkTheme, dynamicColor = dynamicColor)"))
        val activity = read("app/src/main/java/com/vrec/app/MainActivity.kt")
        assertTrue(activity.contains("colorScheme.background.luminance() > 0.179f"))
        assertTrue(activity.contains("colorScheme.surfaceContainer.luminance() > 0.179f"))
        assertTrue(activity.contains("isAppearanceLightStatusBars = lightStatus"))
        assertTrue(activity.contains("isAppearanceLightNavigationBars = lightNavigation"))
        assertTrue(theme.contains("N2K02DashboardTheme(coolDarkPalette = true, content = content)"))
        assertTrue(list.contains("N2K02DashboardSearchField("))
        assertTrue(list.contains("if (search != it) selectedPaths = emptySet()"))
        assertTrue(list.contains("IconButton(onClick = { refresh++ }, modifier = Modifier.size(48.dp))"))
        assertTrue(list.contains("IconButton(onClick = { overflowOpen = true }, modifier = Modifier.size(48.dp))"))
        assertTrue(badges.contains("FlowRow("))
        assertTrue(badges.contains("DirectionBadge(directionLabel, dark)"))
        assertTrue(settings.contains("N2K02DashboardSectionHeader("))
        assertTrue(settings.contains("N2K02SettingsGroup("))
        assertTrue(settings.contains("N2K02SettingsToggleRow("))
        assertTrue(settings.contains("onClick = { onSectionChange(destination) }"))
        assertTrue(settings.contains("onClick = { onSectionChange(SettingsDestination.UPDATES) }"))
        assertTrue(release.contains("dashboard-home-dark-large"))
        assertTrue(release.contains("recordings-dark-large"))
    }

    @Test fun sharedBackgroundAndMeaningfulStatusColorsRemainConsistent() {
        val main = read("app/src/main/java/com/vrec/app/MainActivity.kt")
        val initial = read("app/src/main/java/com/vrec/app/ui/InitialConnectionChoice.kt")
        val access = read("app/src/main/java/com/vrec/app/ui/PermissionDashboardCard.kt")
        val adb = read("app/src/main/java/com/vrec/app/ui/AdbDashboard.kt")
        val shizuku = read("app/src/main/java/com/vrec/app/ui/ShizukuSettingsPage.kt")
        val backup = read("app/src/main/java/com/vrec/app/ui/RecordingBackupPage.kt")
        val list = read("app/src/main/java/com/vrec/app/ui/RecordingsList.kt")
        val release = read(".github/scripts/release-check.sh")
        assertTrue(main.contains("containerColor = MaterialTheme.colorScheme.background"))
        assertTrue(main.contains("color = MaterialTheme.colorScheme.background"))
        assertTrue(initial.contains("color = MaterialTheme.colorScheme.background"))
        assertTrue(access.contains("tone.colorsFor(MaterialTheme.colorScheme.surfaceContainerLow)"))
        assertTrue(access.contains("Modifier.weight(1f).heightIn(min = 48.dp)"))
        assertTrue(adb.contains("N2K02DashboardStatusChip("))
        assertTrue(shizuku.contains("N2K02SettingsGroup(title = \"Connection diagnostics\")"))
        assertTrue(shizuku.contains("ShizukuPermissionSetup.request(context)"))
        assertTrue(backup.contains("N2K02DashboardPanel("))
        assertTrue(backup.contains("LocalRecordingBackup.export(context, uri, password)"))
        assertTrue(list.contains("FlowRow("))
        assertTrue(list.contains("dateFmt.format(Date(rec.startedAt))"))
        assertTrue(release.contains("dashboard-settings-grouped-large"))
        assertTrue(release.contains("connection-settings"))
        assertTrue(release.contains("backup-settings"))
        assertTrue(release.contains("Rust metadata (array|object) scan active"))
    }

    @Test fun darkRecordingMetadataUsesNeutralSurfacesWithoutLosingMeaningfulDirection() {
        val badges = read("app/src/main/java/com/vrec/app/ui/RecordingMetadataBadges.kt")
        val access = read("app/src/main/java/com/vrec/app/ui/TelecomAdbInstructionCard.kt")
        assertTrue(badges.contains("val sourceTint = if (dark) MaterialTheme.colorScheme.onSurfaceVariant"))
        assertTrue(badges.contains("val fill = if (dark) scheme.surfaceContainerHigh"))
        assertTrue(badges.contains("val stroke = if (dark) scheme.outlineVariant"))
        assertTrue(badges.contains("if (video && !dark)"))
        assertTrue(badges.contains("Icons.Filled.CallReceived"))
        assertTrue(badges.contains("Icons.Filled.CallMade"))
        assertTrue(badges.contains("contentDescription = if (video) \"Video call\" else \"Call\""))
        assertTrue(badges.contains("if (drawable != null)"))
        assertTrue(access.contains("N2K02DashboardStatusChip("))
        assertTrue(access.contains("N2K02DashboardTone.GOOD"))
        assertTrue(access.contains("N2K02DashboardTone.WARN"))
        assertTrue(access.contains("N2K02DashboardTone.NEUTRAL"))
    }

    @Test fun helperActionsAndPermissionsRemainGuarded() {
        val adb = read("app/src/main/java/com/vrec/app/ui/AdbDashboard.kt")
        val setup = read("app/src/main/java/com/vrec/app/ui/LocalAdbHomeCard.kt")
        val access = read("app/src/main/java/com/vrec/app/ui/PermissionDashboardCard.kt")
        assertTrue(adb.contains("enabled = !busy && !recordingActive && !healthy"))
        assertTrue(adb.contains("enabled = !busy && !recordingActive && healthy"))
        assertTrue(adb.contains("AdbPrivilegedApiHelper.stop(context)"))
        assertTrue(adb.contains("AdbLifecycle.coordinateSetup"))
        assertTrue(setup.contains("AdbForegroundSetup.begin(context)"))
        assertTrue(access.contains("tryGrant(label)"))
        assertTrue(access.contains("PermissionDashboardPolicy.requiredForRecording"))
    }
}
