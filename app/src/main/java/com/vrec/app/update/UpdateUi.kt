package com.vrec.app.update

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue

/** Dedicated update page, matching PCL's in-app updater workflow. */
@Composable
fun UpdateScreen() {
    val experimental by com.vrec.app.LiveUpdater.experimentalEnabled.collectAsState()
    dev.n2k02.updater.N2K02UpdatePage(
        controller = com.vrec.app.LiveUpdater.controller,
        installGuard = com.vrec.app.LiveUpdater.installGuard,
        experimentalEnabled = experimental,
        onExperimentalEnabledChange = com.vrec.app.LiveUpdater::setExperimentalEnabled,
    )
}
