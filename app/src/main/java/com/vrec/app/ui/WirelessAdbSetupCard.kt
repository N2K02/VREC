package com.vrec.app.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vrec.app.calls.VrecAccessibilityService
import com.vrec.app.experimental.adb.LocalWirelessAdb

/** Render existing discovery state. Only a setup button starts wireless discovery. */
@Composable
fun WirelessAdbSetupCard() {
    val context = LocalContext.current
    val wireless by LocalWirelessAdb.status.collectAsState()
    val resumeTick = rememberOnResumeTick()
    val accessibilityEnabled = androidx.compose.runtime.remember(resumeTick) {
        VrecAccessibilityService.isEnabled(context)
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Wireless ADB setup", style = MaterialTheme.typography.titleSmall)
        Text("In Android’s Wireless debugging settings, choose Pair device with pairing code.",
            style = MaterialTheme.typography.bodySmall)
        if (!accessibilityEnabled) {
            Text("Enable the Accessibility reader to pair from that Android dialog.",
                style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = {
                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }, modifier = Modifier.fillMaxWidth()) { Text("Enable Accessibility") }
        }
        OutlinedButton(onClick = { LocalWirelessAdb.openSettings(context) },
            modifier = Modifier.fillMaxWidth()) { Text("Open Wireless debugging") }
        if (wireless.scanning || wireless.pairingPort != null || wireless.connectPort != null) {
            Text(wireless.message, style = MaterialTheme.typography.bodySmall)
        }
    }
}
