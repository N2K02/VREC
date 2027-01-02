package com.vrec.app

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** Protect the mRadio-inspired Settings grouping while retaining app-specific pages. */
class SettingsConsistencyContractTest {
    @Test fun settingsRowsAndUpdatesFollowConsistentOrder() {
        val relative = "app/src/main/java/com/vrec/app/ui/SettingsScreen.kt"
        val source = listOf(File(relative), File("../$relative"))
            .firstOrNull { it.isFile }?.readText() ?: error("Missing $relative")
        val menu = source.substringAfter("if (section == null) {", "")
        assertTrue("Settings section missing", menu.isNotBlank())
        assertTrue(!menu.contains("Manage ADB recording"))
        val capture = menu.indexOf("N2K02SettingsGroup(title = \"Capture and playback\")")
        val storage = menu.indexOf("N2K02SettingsGroup(title = \"Storage and access\")")
        val app = menu.indexOf("N2K02SettingsGroup(title = \"App\")")
        val update = menu.indexOf("title = SettingsDestination.UPDATES.title")
        assertTrue("Settings groups and separate update footer", capture >= 0 && capture < storage && storage < app && app < update)
        assertTrue("Only inside groups, use inset dividers", menu.substring(capture, storage).contains("N2K02SettingsDivider()") &&
            menu.substring(storage, app).contains("N2K02SettingsDivider()"))
        assertTrue("Update footer opens the same destination", menu.contains("onClick = { onSectionChange(SettingsDestination.UPDATES) }"))
        assertTrue("Connection belongs before the update footer",
            menu.indexOf("SettingsDestination.CONNECTION") in storage until app)
        for (destination in listOf("RECORDING", "FLOATING_CONTROLS", "VOIP", "TRANSCRIPTS"))
            assertTrue(menu.indexOf("SettingsDestination.$destination") in capture until storage)
        assertTrue(menu.indexOf("SettingsDestination.BACKUP") in storage until app)
        assertTrue("Unified Connection has a descriptive title and icon",
            source.contains("CONNECTION(\"Connection\"") && source.contains("Icons.Rounded.SettingsInputAntenna"))
        assertTrue("Shizuku settings must keep their own permission flow", source.contains("ShizukuSettingsPage()"))
        assertTrue("ADB Settings must keep the shared core",
            source.contains("VrecAdbOptions(") && source.contains("SharedAdbHostAdapter.core(context).setOption(option, enabled)"))
        assertTrue("No secondary setup wizard in Settings", !source.contains("AdbSetupProgressCard("))
        assertTrue("Connection retains permission and status diagnostics without the guided test",
            !source.contains("TEST_RECORDING") && source.contains("PermissionDashboardCard()") &&
                source.contains("CopyConnectionStatusButton()"))
    }
}
