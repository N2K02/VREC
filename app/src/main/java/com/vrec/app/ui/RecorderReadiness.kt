package com.vrec.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.vrec.app.experimental.daemon.AdbPrivilegedApiHelper
import com.vrec.app.experimental.daemon.ExperimentalCaptureDaemon
import com.vrec.app.isReady

@Composable
fun rememberReadiness(): Boolean {
    val context = LocalContext.current
    val tick = rememberOnResumeTick()
    val shellReady by ExperimentalCaptureDaemon.ready.collectAsState()
    val helperState by AdbPrivilegedApiHelper.state.collectAsState()
    // Update the Home readiness indicator as ADB helper state changes, not just on resume.
    return remember(tick, shellReady, helperState) { isReady(context) }
}
