package com.vrec.app.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ConnectionMethodCardContractTest {
    private fun source(name: String): String = listOf(
        File("src/main/java/com/vrec/app/ui/$name.kt"),
        File("app/src/main/java/com/vrec/app/ui/$name.kt"),
    ).first { it.isFile }.readText()

    @Test fun bothScreensUseTheSameRadioSelectionCard() {
        val first = source("InitialConnectionChoice")
        val settings = source("SettingsScreen")
        assertTrue(first.contains("ConnectionMethodCard(selected = choice"))
        assertTrue(first.contains("mutableStateOf(ConnectionBackend.ADB)"))
        assertTrue(first.contains("onContinue(choice)"))
        assertFalse(first.contains("FilterChip"))
        assertTrue(settings.contains("selected = active"))
        assertTrue(settings.contains("onSelect = onBackendChoice"))
        assertTrue(settings.contains("enabled = !methodLocked"))
        assertTrue(settings.contains("Finishing recorder shutdown"))
        assertFalse(settings.contains("tap Quit, then reopen VREC"))
    }

    @Test fun radioRowsAreExclusiveAccessibleAndThemeAware() {
        val card = source("ConnectionMethodCard")
        assertTrue(card.contains("Modifier.selectableGroup()"))
        assertTrue(card.contains("role = Role.RadioButton"))
        assertTrue(card.contains("selected = selected == backend"))
        assertTrue(card.contains("onClick = { onSelect(backend) }"))
        assertTrue(card.contains("RadioButton(selected = selected == backend, onClick = null"))
        assertTrue(card.contains("HorizontalDivider"))
        assertTrue(card.contains("MaterialTheme.colorScheme"))
        assertTrue(card.contains("Default · LocalADB shared engine"))
        assertTrue(card.contains("Permission-based shell service"))
        assertFalse(card.contains("ConnectionBackend.activateAfterQuit"))
    }
}
