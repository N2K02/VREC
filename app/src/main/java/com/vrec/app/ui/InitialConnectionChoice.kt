package com.vrec.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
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
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground) {
        Column(
            modifier = Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Connection selection", style = MaterialTheme.typography.headlineSmall)
            Text("Choose which connection VREC should use before granting permissions.")
            ConnectionMethodCard(selected = choice, onSelect = { choice = it })
            Button(onClick = { onContinue(choice) }, modifier = Modifier.fillMaxWidth()) {
                Text("Continue with ${choice.title}")
            }
        }
    }
}
