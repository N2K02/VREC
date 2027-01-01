package com.vrec.app.ui

import dev.n2k02.theme.N2K02DashboardPanel
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.vrec.app.backup.LocalRecordingBackup
import com.vrec.app.backup.RecordingBackupArchive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object LocalRecordingBackupPicker {
    fun exportIntent(): Intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType("application/octet-stream")
        .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        .putExtra(Intent.EXTRA_TITLE, "VREC-backup.vrecbackup")

    fun restoreIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType("*/*")
        .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

@Composable
internal fun RecordingBackupPage() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    // Do not leave the password or URI in saved state, a ViewModel or preferences.
    var pendingExport by remember { mutableStateOf<CharArray?>(null) }
    var restoreUri by remember { mutableStateOf<Uri?>(null) }
    var showExportPassword by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose { pendingExport?.fill('\u0000') }
    }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val password = pendingExport
        pendingExport = null
        val uri = result.data?.data?.takeIf { result.resultCode == Activity.RESULT_OK }
        if (uri == null || password == null) {
            password?.fill('\u0000')
            if (uri != null) {
                message = "The backup did not start. Use Create backup again."
                scope.launch {
                    if (!removeIncompleteBackup(context, uri))
                        message = message?.plus(" An empty file may remain at the selected location.")
                }
            }
        } else {
            busy = true
            scope.launch {
                var success = false
                try {
                    val count = LocalRecordingBackup.export(context, uri, password)
                    success = true
                    message = "Encrypted backup saved ($count recordings)."
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    message = when (failure) {
                        is LocalRecordingBackup.Busy, is LocalRecordingBackup.NoRecordings -> failure.message
                        else -> "Could not save the encrypted backup. Check available storage and try again."
                    }
                } finally {
                    password.fill('\u0000')
                    if (!success) {
                        if (!removeIncompleteBackup(context, uri)) message = message?.plus(" An incomplete backup may remain at the selected location.")
                    }
                    busy = false
                }
            }
        }
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) restoreUri = result.data?.data
    }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        N2K02DashboardPanel(modifier = Modifier.fillMaxWidth()) {
        Text(
            "Protect saved recordings and their details with a passphrase. VREC does not upload the backup. " +
                "Keep the passphrase safe: it cannot be recovered.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Button(onClick = { message = null; showExportPassword = true }, enabled = !busy && pendingExport == null,
            modifier = Modifier.fillMaxWidth()) {
            Text("Create encrypted backup")
        }
        OutlinedButton(
            onClick = {
                message = null
                try { restore.launch(LocalRecordingBackupPicker.restoreIntent()) }
                catch (_: Exception) { message = "Android could not open the local file picker." }
            },
            enabled = !busy && pendingExport == null,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Restore from backup") }
        if (busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Working with your backup. Keep this page open.")
        }
        message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
    }

    if (showExportPassword) {
        BackupPassphraseDialog(
            creating = true,
            onDismiss = { showExportPassword = false },
            onContinue = { password ->
                showExportPassword = false
                pendingExport = password
                try { export.launch(LocalRecordingBackupPicker.exportIntent()) }
                catch (_: Exception) {
                    pendingExport = null
                    password.fill('\u0000')
                    message = "Android could not open the local file picker."
                }
            },
        )
    }
    restoreUri?.let { uri ->
        BackupPassphraseDialog(
            creating = false,
            onDismiss = { restoreUri = null },
            onContinue = { password ->
                restoreUri = null
                busy = true
                scope.launch {
                    try {
                        val result = LocalRecordingBackup.restore(context, uri, password)
                        message = "Restored ${result.added} recordings. Skipped ${result.skipped} that already exist."
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        message = when (failure) {
                            is LocalRecordingBackup.Busy, is LocalRecordingBackup.InvalidBackup -> failure.message
                            else -> "Restore did not finish. Check available storage and try again."
                        }
                    } finally {
                        password.fill('\u0000')
                        busy = false
                    }
                }
            },
        )
    }
}

private suspend fun removeIncompleteBackup(context: android.content.Context, uri: Uri): Boolean =
    withContext(NonCancellable + Dispatchers.IO) {
        // ACTION_CREATE_DOCUMENT does not return an existing document.
        // Only remove the newly created incomplete output.
        runCatching {
            uri.scheme == android.content.ContentResolver.SCHEME_CONTENT &&
                DocumentsContract.deleteDocument(context.contentResolver, uri)
        }.getOrDefault(false)
    }

@Composable
private fun BackupPassphraseDialog(
    creating: Boolean,
    onDismiss: () -> Unit,
    onContinue: (CharArray) -> Unit,
) {
    var entered by remember { mutableStateOf("") }
    var repeated by remember { mutableStateOf("") }
    val ready = entered.isNotEmpty() && (!creating ||
        entered.length >= RecordingBackupArchive.MIN_NEW_PASSWORD && entered == repeated)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (creating) "Set backup passphrase" else "Unlock backup") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (creating) Text("Use at least 12 characters. Recordings and call details are encrypted together.")
                else Text("Restore adds missing recordings without replacing existing files.")
                OutlinedTextField(
                    value = entered,
                    onValueChange = { entered = it.take(RecordingBackupArchive.MAX_PASSWORD) },
                    singleLine = true, label = { Text("Passphrase") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = PasswordVisualTransformation(),
                )
                if (creating) OutlinedTextField(
                    value = repeated,
                    onValueChange = { repeated = it.take(RecordingBackupArchive.MAX_PASSWORD) },
                    singleLine = true, label = { Text("Confirm passphrase") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = PasswordVisualTransformation(),
                )
            }
        },
        confirmButton = {
            Button(enabled = ready, onClick = {
                val password = entered.toCharArray()
                entered = ""
                repeated = ""
                onContinue(password)
            }) { Text(if (creating) "Choose location" else "Restore") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
