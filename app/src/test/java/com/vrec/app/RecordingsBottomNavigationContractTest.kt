package com.vrec.app

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** One library entry on Home, with only Home, Settings and Quit in the bottom bar. */
class RecordingsBottomNavigationContractTest {
    private fun mainSource(): String {
        val relative = "com/vrec/app/MainActivity.kt"
        return listOf(
            File("app/src/main/java", relative),
            File("src/main/java", relative),
        ).firstOrNull { it.isFile }?.readText() ?: error("Missing $relative")
    }

    @Test fun bottomBarKeepsHomeSettingsAndQuitInThatOrder() {
        val source = mainSource()
        val nav = source.substringAfter("NavigationBar(").substringBefore("onClick = {")
        val home = nav.indexOf("Triple(Screen.HOME")
        val settings = nav.indexOf("Triple(Screen.SETTINGS")
        assertTrue(home >= 0 && home < settings)
        assertFalse(nav.contains("Triple(Screen.RECORDINGS"))
        assertTrue(source.indexOf("label = { Text(\"Quit\") }") > source.indexOf("Triple(Screen.SETTINGS"))
        assertTrue(source.contains("Screen.RECORDINGS -> androidx.compose.foundation.layout.Box("))
        assertTrue(source.contains("initialRecordingPath = initialRecordingPath"))
    }

    @Test fun homeHasOneRecordingsEntryAndAPrimaryRecorderCard() {
        val source = mainSource()
        val home = source.substringAfter("private fun HomeScreen(").substringBefore("private fun RecordingMasterCard(")
        assertFalse(home.contains("Text(\"Explore\""))
        assertTrue(home.contains("RecordingMasterCard("))
        assertTrue(home.contains("onClick = onOpenRecordings"))
        assertTrue(source.contains("onOpenRecordings = { navigateTo(Screen.RECORDINGS) }"))
        assertTrue(home.contains("onManageConnection()"))
        assertFalse(home.contains("LocalAdbHomeCard("))
    }
}
