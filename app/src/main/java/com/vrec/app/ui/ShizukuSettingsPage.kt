package com.vrec.app.ui

import android.content.Intent
import android.net.Uri
import android.content.pm.PackageManager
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
import rikka.shizuku.Shizuku

/** Identical Shizuku connection screen in N2K02 apps; no cached grant is trusted. */
@Composable
fun ShizukuSettingsPage(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var revision by remember { mutableIntStateOf(0) }
    DisposableEffect(Unit) {
        val received = Shizuku.OnBinderReceivedListener { revision++ }
        val dead = Shizuku.OnBinderDeadListener { revision++ }
        val granted = Shizuku.OnRequestPermissionResultListener { _, _ -> revision++ }
        Shizuku.addBinderReceivedListenerSticky(received)
        Shizuku.addBinderDeadListener(dead)
        Shizuku.addRequestPermissionResultListener(granted)
        onDispose {
            Shizuku.removeBinderReceivedListener(received)
            Shizuku.removeBinderDeadListener(dead)
            Shizuku.removeRequestPermissionResultListener(granted)
        }
    }
    val state = remember(revision) {
        val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val allowed = alive && runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        val uid = if (allowed) runCatching { Shizuku.getUid() }.getOrNull() else null
        Triple(alive, allowed, uid)
    }
    val connected = state.first
    val allowed = state.second
    val uid = state.third
    val ready = connected && allowed && uid == Process.SHELL_UID
    val recorderReady by ExperimentalCaptureDaemon.ready.collectAsState()
    val watcherIssue by ExperimentalCaptureDaemon.watcherIssue.collectAsState()
    val helperSetupBusy by AdbForegroundSetup.busy.collectAsState()
    val helperStatus by ExperimentalRecording.status.collectAsState()
    val setupFailed by LocalAdbMiddleware.lastSetupFailed.collectAsState()
    val setupMessage by LocalAdbMiddleware.message.collectAsState()
    Column(modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Card(
            shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(containerColor = if (ready)
                MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh)
        ) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Rounded.SettingsInputAntenna, null, modifier = Modifier.size(30.dp),
                        tint = MaterialTheme.colorScheme.primary)
                    Column {
                        Text("Shizuku status", style = MaterialTheme.typography.titleLarge)
                        Text("Secure shell service", style = MaterialTheme.typography.bodySmall)
                    }
                }
                StatusBadge(if (ready) "CONNECTED · SHELL READY" else "ACTION REQUIRED", ready)
                Text(if (ready) "Authorized to use the running Shizuku service."
                    else "Start a Shizuku server and approve VREC's Shizuku access.",
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
        Card(shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Connection diagnostics", style = MaterialTheme.typography.titleMedium)
                DiagnosticRow("Server", if (connected) "ONLINE" else "OFFLINE", connected)
                HorizontalDivider()
                DiagnosticRow("Permission", if (allowed) "GRANTED" else "REQUIRED", allowed)
                HorizontalDivider()
                DiagnosticRow("Shell identity", if (ready) "UID 2000" else "NOT VERIFIED", ready)
            }
        }
        Card(shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                        runCatching { Shizuku.requestPermission(2902) }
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
                OutlinedButton(onClick = { revision++ }, modifier = Modifier.fillMaxWidth()) {
                    Text("Refresh connection status")
                }
                Text("Recording helper", style = MaterialTheme.typography.titleMedium)
                val healthy = recorderReady && watcherIssue == null
                StatusBadge(when {
                    !recorderReady -> "INACTIVE"
                    !healthy -> "WATCHER NEEDS ATTENTION"
                    else -> "READY"
                }, healthy)
                if (recorderReady) watcherIssue?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall)
                }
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
}

@Composable
private fun DiagnosticRow(label: String, badge: String, good: Boolean) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f))
        StatusBadge(badge, good)
    }
}

@Composable
private fun StatusBadge(label: String, good: Boolean) {
    Surface(shape = RoundedCornerShape(50),
        color = if (good) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.secondaryContainer) {
        Text(label, modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            style = MaterialTheme.typography.labelMedium)
    }
}
