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
        val divider = menu.indexOf("HorizontalDivider()")
        val update = menu.indexOf("headlineContent = { Text(SettingsDestination.UPDATES.title) }")
        assertTrue("Divider must separate settings and updates", divider >= 0 && update > divider)
        assertTrue("Connection belongs before the update footer",
            menu.indexOf("SettingsDestination.CONNECTION") in 0 until divider)
        assertTrue("Unified Connection has a descriptive title and icon",
            source.contains("CONNECTION(\"Connection\"") && source.contains("Icons.Rounded.SettingsInputAntenna"))
        assertTrue("Shizuku settings must keep their own permission flow", source.contains("ShizukuSettingsPage()"))
        assertTrue("ADB Settings must keep the shared core",
            source.contains("dev.n2k02.adb.core.AdbConnectionSettingsPage("))
        assertTrue("No secondary setup wizard in Settings", !source.contains("AdbSetupProgressCard("))
        assertTrue("Connection has guided test and safe diagnostic copy",
            source.contains("SettingsDestination.TEST_RECORDING") && source.contains("CopyConnectionStatusButton()"))
    }
}
