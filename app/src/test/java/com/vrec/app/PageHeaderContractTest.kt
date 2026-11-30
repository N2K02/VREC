package com.vrec.app

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lightweight source-level regression guard for the mRadio header contract.
 * Visual layout and playback behavior still require Android UI validation.
 */
class PageHeaderContractTest {
    private fun source(): String {
        val relative = "com/vrec/app/MainActivity.kt"
        return listOf(File("src/main/java", relative), File("app/src/main/java", relative))
            .firstOrNull { it.isFile }?.readText()
            ?: error("Missing app UI source: $relative")
    }

    @Test fun pageHeaderHasLeadingIconAndRightSideAppName() {
        val text = source()
        assertTrue(text.contains("private fun VrecBrandHeader("))
        val header = text.substringAfter("private fun VrecBrandHeader(")
            .substringBefore("/** Animated indicator")
        assertTrue("Missing page icon in header", header.contains("Icon(icon,"))
        assertTrue("Settings subpage supplies its own icon", text.contains("settingsSection?.icon"))
        assertTrue("Missing header Up action", header.contains("Navigate up"))
        assertTrue("Missing application icon", header.contains("getApplicationIcon(ctx.packageName)"))
        assertTrue("Missing application name in header", header.contains("Text(\"VRec\""))
    }

    @Test fun appTitleIsNotProvidedBySharedUpdater() {
        val header = source().substringAfter("private fun VrecBrandHeader(")
            .substringBefore("/** Animated indicator")
        assertFalse("App header should not duplicate updater title", header.contains("N2K02UpdateTitle("))
    }
}
