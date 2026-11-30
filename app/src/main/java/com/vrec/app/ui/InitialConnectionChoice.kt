package com.vrec.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.vrec.app.experimental.adb.ConnectionBackend

@Composable
internal fun InitialConnectionChoice(onContinue: (ConnectionBackend) -> Unit) {
    var choice by rememberSaveable { mutableStateOf(ConnectionBackend.ADB) }
    Surface(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Connect VREC", style = MaterialTheme.typography.headlineSmall)
            Text("Choose which connection VREC should use before granting permissions.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ConnectionBackend.entries.forEach { backend ->
                    FilterChip(
                        selected = choice == backend,
                        onClick = { choice = backend },
                        label = { Text(backend.title) },
                    )
                }
            }
            Text(if (choice == ConnectionBackend.ADB)
                "Use Wireless debugging or an authorized ADB connection."
            else "Start Shizuku and grant VREC access. VREC won't use ADB pairing.")
            Button(onClick = { onContinue(choice) }, modifier = Modifier.fillMaxWidth()) {
                Text("Continue with ${choice.title}")
            }
        }
    }
}
