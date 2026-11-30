package com.vrec.app

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Protect the bottom Quit menu and its app-owned shutdown behavior. */
class QuitNavigationContractTest {
    @Test fun quitStaysBesideSettingsAndOldControlsDoNotReturn() {
        val relative = "app/src/main/java/com/vrec/app/MainActivity.kt"
        val src = listOf(File(relative), File("../$relative"))
            .firstOrNull { it.isFile }?.readText() ?: error("Missing $relative")
        assertTrue("Missing label = { Text(Settings) }", src.contains("Triple(Screen.SETTINGS, \"Settings\", Icons.Rounded.Settings)"))
        assertTrue("Missing label = { Text(Quit) }", src.contains("label = { Text(\"Quit\") }"))
        assertTrue("Quit must enforce idle capture", src.contains("VrecQuitSafety.idle("))
        assertTrue("Quit must import before disconnect", src.contains("VrecQuitSafety.sequence("))
        assertTrue("Quit must preserve failure recovery", src.contains("Safe shutdown was not confirmed"))
        assertTrue("Missing finishAndRemoveTask()", src.contains("finishAndRemoveTask()"))
        val oldBackendStopped = src.indexOf("AdbLifecycle.quit(app)")
        val switch = src.indexOf("selectedForNextOpen != null && !VrecQuitSafety.finishBackendSwitch(")
        val activityFinish = src.indexOf("finishAndRemoveTask()", switch)
        assertTrue("Only a switch after transport shutdown may restore the setting",
            oldBackendStopped >= 0 && switch > oldBackendStopped && activityFinish > switch)

        assertTrue(
            "Quit must follow Settings in the bottom menu",
            src.indexOf("label = { Text(\"Quit\") }") > src.indexOf("Triple(Screen.SETTINGS, \"Settings\", Icons.Rounded.Settings)"),
        )
    }
}
