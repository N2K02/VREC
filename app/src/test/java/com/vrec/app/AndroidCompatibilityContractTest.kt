package com.vrec.app

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class AndroidCompatibilityContractTest {
    private val androidNs = "http://schemas.android.com/apk/res/android"
    private fun source(path: String): File =
        listOf(File("src/main/$path"), File("app/src/main/$path")).first { it.isFile }

    private fun elements(path: String, tag: String): List<Element> {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val nodes = factory.newDocumentBuilder().parse(source(path)).getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    @Test fun telecomObserverIsOffBeforeAndroid12() {
        val service = elements("AndroidManifest.xml", "service").single {
            it.getAttributeNS(androidNs, "name") == ".calls.VrecInCallService"
        }
        assertEquals("@bool/vrec_in_call_service_enabled", service.getAttributeNS(androidNs, "enabled"))
        fun enabled(folder: String) = elements("res/$folder/calls.xml", "bool").single {
            it.getAttribute("name") == "vrec_in_call_service_enabled"
        }.textContent.trim()
        assertEquals("false", enabled("values"))
        assertEquals("true", enabled("values-v31"))
    }

    @Test fun lightNavigationBarResourceOnlyAppearsFromApi27() {
        for ((folder, styledValue) in listOf("values" to "true", "values-night" to "false")) {
            fun navItem(dir: String) = elements("res/$dir/themes.xml", "item").singleOrNull {
                it.getAttribute("name") == "android:windowLightNavigationBar"
            }?.textContent?.trim()
            assertNull(navItem(folder))
            assertEquals(styledValue, navItem("$folder-v27"))
        }
    }

    @Test fun preApi28CallerExtractionCanUseLegacyFieldsWithoutPlatformPerson() {
        val source = source("java/com/vrec/app/calls/CallMetadataResolver.kt").readText()
        val entry = source.substringAfter("fun fromNotification(").substringBefore("private data class PersonDetails")
        assertTrue(entry.contains("Build.VERSION.SDK_INT >= Build.VERSION_CODES.P"))
        assertTrue(entry.contains("else PlatformPeople(null, emptyList())"))
        assertTrue(entry.contains("android.callPersonCompat"))
        assertTrue(entry.contains("Notification.EXTRA_TITLE"))
        assertFalse(entry.contains("getParcelable"))
        val guarded = source.substringAfter("@RequiresApi(Build.VERSION_CODES.P)")
        assertTrue(guarded.contains("private fun readPlatformPeople"))
        assertTrue(guarded.contains("Person::class.java"))
    }
}
