package com.vrec.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp

/** One opt-in dashboard color scheme for Home, library, and connection panels. */
internal object HomePanelStyle {
    @Composable
    fun color(highlight: Boolean = false): Color {
        val scheme = MaterialTheme.colorScheme
        return if (highlight) {
            if (scheme.surface.luminance() < 0.5f) scheme.surfaceContainerHigh
            else scheme.secondaryContainer
        } else scheme.surfaceContainerLow
    }

    @Composable
    fun border(highlight: Boolean = false): BorderStroke {
        val stroke = borderColor(highlight)
        return BorderStroke(1.dp, stroke)
    }

    @Composable
    fun borderColor(highlight: Boolean = false): Color {
        val scheme = MaterialTheme.colorScheme
        return if (highlight) scheme.outline else scheme.outlineVariant
    }

    @Composable
    fun activeBorderColor(): Color = borderColor(highlight = true)
}
