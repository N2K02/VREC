package com.vrec.app

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Home card and bottom menu share one library destination. */
class RecordingsBottomNavigationContractTest {
    private fun mainSource(): String {
        val relative = "com/vrec/app/MainActivity.kt"
        return listOf(
            File("app/src/main/java", relative),
            File("src/main/java", relative),
        ).firstOrNull { it.isFile }?.readText() ?: error("Missing $relative")
    }

    @Test fun bottomBarKeepsHomeRecordingsSettingsAndQuitInThatOrder() {
        val source = mainSource()
        val nav = source.substringAfter("NavigationBar(").substringBefore("onClick = {")
        val home = nav.indexOf("Triple(Screen.HOME")
        val settings = nav.indexOf("Triple(Screen.SETTINGS")
        val recordings = nav.indexOf("Triple(Screen.RECORDINGS")
        assertTrue(home >= 0 && home < recordings && recordings < settings)
        assertTrue(nav.contains("selected = screen == destination"))
        assertFalse(nav.contains("screen == Screen.RECORDINGS"))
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
        assertTrue(home.contains("RecordingStore.revision.collectAsState()"))
        assertTrue(home.contains("withContext(Dispatchers.IO)"))
        assertTrue(home.contains("RecordingLibraryStats.from(RecordingStore.list(context))"))
        assertTrue(home.contains("RecordingLibraryStatBadges(libraryStats)"))
        assertTrue(source.contains("onOpenRecordings = { navigateTo(Screen.RECORDINGS) }"))
        assertTrue(home.contains("onManageConnection()"))
        assertFalse(home.contains("LocalAdbHomeCard("))
    }
}
