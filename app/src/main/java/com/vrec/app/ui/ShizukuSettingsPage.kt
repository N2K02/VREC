package com.vrec.app.ui

import dev.n2k02.theme.N2K02DashboardPanel
import dev.n2k02.theme.N2K02DashboardSectionHeader
import dev.n2k02.theme.N2K02DashboardStatusChip
import dev.n2k02.theme.N2K02DashboardTone
import dev.n2k02.theme.N2K02SettingsGroup
import dev.n2k02.theme.N2K02SettingsRow
import dev.n2k02.theme.N2K02SettingsDivider

import android.content.Intent
import android.net.Uri
import android.os.Process
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SettingsInputAntenna
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vrec.app.experimental.adb.AdbForegroundSetup
import com.vrec.app.experimental.adb.ExperimentalRecording
import com.vrec.app.experimental.adb.LocalAdbMiddleware
import com.vrec.app.experimental.daemon.ExperimentalCaptureDaemon
import com.vrec.app.experimental.adb.ShizukuPermissionSetup

/** Identical Shizuku connection screen in N2K02 apps; no cached grant is trusted. */
@Composable
fun ShizukuSettingsPage(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var revision by remember { mutableIntStateOf(0) }
    val state = rememberShizukuStatus(resumeSetup = true, refresh = revision)
    val connected = state.serverOnline
    val allowed = state.permissionGranted
    val uid = state.shellUid
    val ready = connected && allowed && uid == Process.SHELL_UID
    val recorderReady by ExperimentalCaptureDaemon.ready.collectAsState()
    val helperSetupBusy by AdbForegroundSetup.busy.collectAsState()
    val helperStatus by ExperimentalRecording.status.collectAsState()
    val setupFailed by LocalAdbMiddleware.lastSetupFailed.collectAsState()
    val setupMessage by LocalAdbMiddleware.message.collectAsState()
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        N2K02DashboardPanel(modifier = Modifier.fillMaxWidth()) {
            N2K02DashboardSectionHeader(
                title = "Shizuku status",
                subtitle = "Secure shell service",
                icon = Icons.Rounded.SettingsInputAntenna,
                tone = if (ready) N2K02DashboardTone.GOOD else N2K02DashboardTone.WARN,
            )
            StatusBadge(if (ready) "CONNECTED · SHELL READY" else "ACTION REQUIRED", ready)
            Text(if (ready) "Authorized to use the running Shizuku service."
                else "Start a Shizuku server and approve VREC's Shizuku access.",
                style = MaterialTheme.typography.bodyMedium)
        }
        N2K02SettingsGroup(title = "Connection diagnostics") {
            DiagnosticRow("Server", if (connected) "ONLINE" else "OFFLINE", connected)
            N2K02SettingsDivider()
            DiagnosticRow("Permission", if (allowed) "GRANTED" else "REQUIRED", allowed)
            N2K02SettingsDivider()
            DiagnosticRow("Shell identity", if (ready) "UID 2000" else "NOT VERIFIED", ready)
        }
        N2K02DashboardPanel(modifier = Modifier.fillMaxWidth()) {
            Text("Manage access", style = MaterialTheme.typography.titleMedium)
                if (!connected) {
                    Button(onClick = {
                        val intent = context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                            ?: context.packageManager.getLaunchIntentForPackage("dev.n2k02.localadb")
                        intent?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let(context::startActivity)
                        revision++
                    }, modifier = Modifier.fillMaxWidth()) { Text("Open Shizuku") }
                } else if (!allowed) {
                    Button(onClick = {
                        ShizukuPermissionSetup.request(context)
                    }, modifier = Modifier.fillMaxWidth()) { Text("Grant Shizuku access") }
                }
                if (!allowed) {
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/guide/setup/")))
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Shizuku setup guide") }
                }
                OutlinedButton(onClick = {
                    revision++
                    ShizukuPermissionSetup.resumeAuthorizedSetup(context)
                }, modifier = Modifier.fillMaxWidth()) {
                    Text("Refresh connection status")
                }
                Text("Recording helper", style = MaterialTheme.typography.titleMedium)
                StatusBadge(if (recorderReady) "HELPER AVAILABLE" else "INACTIVE", recorderReady)
                if (setupFailed || helperStatus.activeTransport == "Shizuku" || helperSetupBusy) {
                    Text(if (setupFailed) setupMessage else helperStatus.message,
                        style = MaterialTheme.typography.bodySmall)
                }
                if (ready) {
                    FilledTonalButton(
                        onClick = { AdbForegroundSetup.begin(context) },
                        enabled = !helperSetupBusy && !helperStatus.busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (recorderReady) "Repair recording helper" else "Start recording helper") }
                }
        }
    }
}

@Composable
private fun DiagnosticRow(label: String, badge: String, good: Boolean) {
    N2K02SettingsRow(title = label, trailing = { StatusBadge(badge, good) })
}

@Composable
private fun StatusBadge(label: String, good: Boolean) {
    N2K02DashboardStatusChip(
        text = label,
        tone = if (good) N2K02DashboardTone.GOOD else N2K02DashboardTone.WARN,
        compact = true,
    )
}
