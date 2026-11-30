package com.vrec.app.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vrec.app.Prefs
import com.vrec.app.calls.CallMonitor
import com.vrec.app.experimental.daemon.ExperimentalCaptureDaemon
import com.vrec.app.recording.CallDirection
import com.vrec.app.recording.GuidedTestCallPolicy
import com.vrec.app.recording.Recording
import com.vrec.app.recording.RecordingStore
import com.vrec.app.recording.RecordingType
import com.vrec.app.recording.RecordingWaveform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class TestCallResult(val summary: String, val path: String? = null)

@Composable
fun GuidedTestCallPage(onOpenRecording: (String) -> Unit) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    // Save the test start on rotation, but not caller information or paths.
    var startedAt by rememberSaveable { mutableLongStateOf(0L) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<TestCallResult?>(null) }

    fun check(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                result = TestCallResult("Couldn’t check the recording. Open Recordings or try again.")
            } finally {
                busy = false
            }
        }
    }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Verify a saved call", style = MaterialTheme.typography.titleMedium)
                Text("1. Turn recording on from Home and check that the helper is ready.")
                Text("2. Begin the test, then make one short cellular call with someone who agrees to be recorded. Both people should speak.")
                Text("3. End the call, return here and check the saved audio.")
                Text("This test doesn’t place a call or change what VREC records.",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        if (startedAt == 0L) {
            Button(enabled = !busy, onClick = {
                check {
                    result = null
                    when {
                        !Prefs.recordingEnabled(app) ->
                            result = TestCallResult("Recording is off. Turn it on from Home first.")
                        CallMonitor.hasLiveCall() ->
                            result = TestCallResult("End the current call before beginning a test.")
                        !ExperimentalCaptureDaemon.watchHealth(app, auditCallHistory = false).first ->
                            result = TestCallResult("The helper isn’t ready to monitor calls. Check Connection and try again.")
                        CallMonitor.hasLiveCall() || !Prefs.recordingEnabled(app) ->
                            result = TestCallResult("Call or recording status changed. Check Home and try again.")
                        else -> startedAt = System.currentTimeMillis()
                    }
                }
            }) { Text("Begin test") }
        } else {
            Text("Make one call within five minutes of beginning the test.")
            Button(enabled = !busy, onClick = {
                check {
                    result = null
                    val now = System.currentTimeMillis()
                    result = when {
                        CallMonitor.hasLiveCall() -> TestCallResult("End the call before checking the recording.")
                        now < startedAt -> TestCallResult("The phone’s clock changed. Reset and begin a new test.")
                        else -> findSavedTest(app, startedAt)
                    }
                }
            }) { Text("Check saved audio") }
            OutlinedButton(enabled = !busy, onClick = {
                startedAt = 0L
                result = null
            }) { Text("Reset test") }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        result?.let { answer ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(answer.summary)
                    answer.path?.let { path ->
                        Button(onClick = { onOpenRecording(path) }) { Text("Open recording and listen") }
                    }
                }
            }
        }
    }
}

private suspend fun findSavedTest(app: Context, startedAt: Long): TestCallResult =
    withContext(Dispatchers.IO) {
        // A call can finish before the authenticated recorder completes its import.
        // This check is read-only and samples the ordinary library, not Android call history.
        repeat(5) { attempt ->
            val recordings = RecordingStore.list(app)
            val candidates = recordings.map {
                GuidedTestCallPolicy.Candidate(it.file.absolutePath, it.startedAt, it.isCellularTestCandidate())
            }
            when (val match = GuidedTestCallPolicy.match(startedAt, System.currentTimeMillis(), candidates)) {
                GuidedTestCallPolicy.Match.Ambiguous ->
                    return@withContext TestCallResult("More than one call was saved in this test window. Reset and make just one test call.")
                is GuidedTestCallPolicy.Match.One -> {
                    val rec = recordings.first { it.file.absolutePath == match.path }
                    val decoded = RecordingWaveform.calculate(rec.file) != null
                    val summary = when (GuidedTestCallPolicy.audioStatus(rec.silent, decoded, rec.audioHealthWarning)) {
                        GuidedTestCallPolicy.Audio.SILENT_FLAG ->
                            "The file was saved, but the helper flagged it as silent. Listen to confirm."
                        GuidedTestCallPolicy.Audio.NOT_CONFIRMED ->
                            "The file was saved, but VREC couldn’t confirm audible samples. Try playback in Recordings."
                        GuidedTestCallPolicy.Audio.WARNING ->
                            "VREC decoded audio, but the helper flagged an audio issue. Listen and check both sides."
                        GuidedTestCallPolicy.Audio.DECODED ->
                            "VREC saved and decoded the audio. Listen to confirm both people can be heard."
                    }
                    return@withContext TestCallResult(summary, match.path)
                }
                GuidedTestCallPolicy.Match.None -> if (attempt < 4) delay(1_500L)
            }
        }
        if (GuidedTestCallPolicy.withinWindow(startedAt, System.currentTimeMillis()))
            TestCallResult("No matching cellular recording is saved yet. Give the import a moment, then check again. If it’s still missing, review Connection and your recording settings.")
        else TestCallResult("No matching recording was saved for this test. Reset and try again.")
    }

private fun Recording.isCellularTestCandidate(): Boolean =
    metadataAvailable && recordingType == RecordingType.ADB &&
        (direction == CallDirection.INCOMING || direction == CallDirection.OUTGOING)
