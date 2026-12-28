package com.vrec.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp

/**
 * Shared elevated/outlined panels for the Home dashboard. Material's default
 * low container merges into the nearly-black VRec background on dark devices.
 * Keep a visible but subdued panel edge in both themes.
 */
internal object HomePanelStyle {
    // Canonical dark-theme palette — single source for all panels and cards.
    private val darkDefault = Color(0xFF272C34)
    private val darkHighlight = Color(0xFF303946)
    private val darkBorder = Color(0xFF596372)

    /** Active-state background for dark theme (e.g. playing recording card). */
    val darkActiveColor: Color get() = darkHighlight

    @Composable
    fun color(highlight: Boolean = false): Color {
        val scheme = MaterialTheme.colorScheme
        return if (scheme.surface.luminance() < 0.5f) {
            if (highlight) darkHighlight else darkDefault
        } else {
            if (highlight) scheme.secondaryContainer else scheme.surfaceContainerHigh
        }
    }

    @Composable
    fun border(highlight: Boolean = false): BorderStroke {
        val stroke = borderColor(highlight)
        return BorderStroke(1.dp, stroke)
    }

    /** Raw border color for use with custom BorderStroke widths. */
    @Composable
    fun borderColor(highlight: Boolean = false): Color {
        val scheme = MaterialTheme.colorScheme
        return if (scheme.surface.luminance() < 0.5f) {
            darkBorder.copy(alpha = if (highlight) 0.94f else 0.64f)
        } else {
            scheme.outlineVariant.copy(alpha = if (highlight) 0.84f else 0.70f)
        }
    }

    /** Stronger border for the active/playing card. */
    @Composable
    fun activeBorderColor(): Color = borderColor(highlight = true)
}
