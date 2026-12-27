package com.vrec.app.ui

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.vrec.app.recording.Recording
import com.vrec.app.transcript.CallInsights
import com.vrec.app.transcript.CallInsightsReader
import com.vrec.app.transcript.ModelState
import com.vrec.app.transcript.SpokenLanguage
import com.vrec.app.transcript.Transcript
import com.vrec.app.transcript.TranscriptModelStore
import com.vrec.app.transcript.TranscriptModelWorker
import com.vrec.app.transcript.TranscriptQueue
import com.vrec.app.transcript.TranscriptRequest
import com.vrec.app.transcript.TranscriptStore
import com.vrec.app.transcript.TranscriptTurn
import com.vrec.app.transcript.Transcripts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Goes up each time the speech process has written something, while this screen is showing. */
@Composable
internal fun rememberTranscriptTick(): Int {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { tick++ }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(Transcripts.ACTION_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }
    return tick
}

/** What the list needs from a transcript: words to search and one line that says what it was about. */
internal data class TranscriptPreview(val searchable: Transcript, val headline: String?)

@Composable
internal fun rememberTranscriptPreviews(recordings: List<Recording>, tick: Int): Map<String, TranscriptPreview> {
    val context = LocalContext.current.applicationContext
    val cache = remember { HashMap<String, Pair<Long, TranscriptPreview>>() }
    return produceState(emptyMap<String, TranscriptPreview>(), recordings, tick) {
        value = withContext(Dispatchers.IO) {
            recordings.mapNotNull { rec ->
                val transcript = TranscriptStore.read(context, rec.file)?.takeIf { it.complete } ?: return@mapNotNull null
                val name = rec.file.name
                val known = synchronized(cache) { cache[name] }?.takeIf { it.first == transcript.workMs }?.second
                name to (known ?: TranscriptPreview(transcript, CallInsightsReader.headline(CallInsightsReader.read(transcript.lines)))
                    .also { synchronized(cache) { cache[name] = transcript.workMs to it } })
            }.toMap()
        }
    }.value
}

private fun downloadSize(context: Context): String = formatSize(Transcripts.modelFor(context).totalBytes)

/** Shown once above the list, until it is used or closed. */
@Composable
internal fun TranscriptOffer(onDone: () -> Unit) {
    val context = LocalContext.current
    Card(shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Read and search your calls", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSecondaryContainer)
            Text("VREC can write down what was said, on this phone. Calls are never sent anywhere. " +
                "It needs one ${downloadSize(context)} download over Wi-Fi, then works by itself.",
                Modifier.padding(end = 8.dp), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { Transcripts.closeOffer(context); onDone() }) { Text("No thanks") }
                TextButton(onClick = { Transcripts.turnOn(context); onDone() }) { Text("Turn on") }
            }
        }
    }
}

/** What the details page can say about one recording's transcript. */
internal object TranscriptLabels {
    fun waiting(modelReady: Boolean, turn: TranscriptTurn, progress: Float): String = when {
        !modelReady -> "Waiting for the speech model to download."
        progress > 0f -> "Writing it down, ${(progress * 100).toInt()}% done."
        turn == TranscriptTurn.OLDER -> "Will be written while the phone charges."
        turn == TranscriptTurn.NEW -> "Will be written shortly, unless the battery is low."
        else -> "Starting…"
    }

    fun finished(transcript: Transcript): String? = when {
        transcript.failure != null -> transcript.failure
        transcript.lines.isEmpty() -> "No speech was found in this recording."
        else -> null
    }
}

private data class TranscriptView(val transcript: Transcript?, val insights: CallInsights?, val request: TranscriptRequest?, val modelReady: Boolean)

@Composable
internal fun TranscriptSection(rec: Recording, canSeek: Boolean, onSeek: (Long) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tick = rememberTranscriptTick()
    var asked by remember { mutableIntStateOf(0) }
    var showAll by remember(rec.file.absolutePath) { mutableStateOf(false) }
    val view by produceState<TranscriptView?>(null, rec.file.absolutePath, rec.modifiedAt, tick, asked) {
        value = withContext(Dispatchers.IO) {
            val transcript = TranscriptStore.read(context, rec.file)
            TranscriptView(transcript, transcript?.takeIf { it.complete }?.let { CallInsightsReader.read(it.lines) },
                TranscriptQueue.get(context, rec.file.name), TranscriptModelStore.ready(context))
        }
    }
    val current = view ?: return
    fun write() {
        scope.launch {
            withContext(Dispatchers.IO) {
                Transcripts.request(context, rec.file)
                if (!Transcripts.isOn(context)) Transcripts.turnOn(context)
            }
            asked++
        }
    }
    RecordingDetailSection("Transcript") {
        val transcript = current.transcript
        val request = current.request
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        when {
            transcript?.complete == true -> {
                TranscriptLabels.finished(transcript)?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = muted)
                }
                if (transcript.lines.isNotEmpty()) {
                    current.insights?.let { InsightsView(it, canSeek, onSeek) }
                    if (current.insights?.isEmpty == false) HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    val lines = if (showAll) transcript.lines else transcript.lines.take(SHORT_LINES)
                    SelectionContainer {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            lines.forEach { TimedLine(it.startMs, it.text, canSeek, onSeek) }
                        }
                    }
                    if (transcript.lines.size > SHORT_LINES) {
                        TextButton(onClick = { showAll = !showAll }) {
                            Text(if (showAll) "Show less" else "Show all ${transcript.lines.size} lines")
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = ::write) { Text("Write again") }
                    if (transcript.lines.isNotEmpty()) {
                        TextButton(onClick = {
                            context.getSystemService(ClipboardManager::class.java)
                                .setPrimaryClip(ClipData.newPlainText("Transcript", transcript.export()))
                        }) { Text("Copy") }
                        TextButton(onClick = {
                            runCatching {
                                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                                    .putExtra(Intent.EXTRA_TEXT, transcript.export()), "Share transcript"))
                            }
                        }) { Text("Share") }
                    }
                }
            }
            request != null -> {
                val progress = transcript?.progress ?: 0f
                Text(TranscriptLabels.waiting(current.modelReady, request.turn, progress),
                    style = MaterialTheme.typography.bodyMedium, color = muted)
                if (progress > 0f) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                if (request.turn != TranscriptTurn.NOW) OutlinedButton(onClick = ::write) { Text("Write it now") }
            }
            else -> {
                Text(if (Transcripts.isOn(context)) "Not written yet."
                    else "VREC can write down what was said, on this phone. Calls are never sent anywhere. " +
                        "It needs one ${downloadSize(context)} download over Wi-Fi, then writes down every call by itself.",
                    style = MaterialTheme.typography.bodyMedium, color = muted)
                Button(onClick = ::write) { Text("Write transcript") }
            }
        }
    }
}

@Composable
private fun InsightsView(insights: CallInsights, canSeek: Boolean, onSeek: (Long) -> Unit) {
    @Composable
    fun Heading(text: String) = Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    if (insights.summary.isNotEmpty()) {
        Heading("Key points")
        insights.summary.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
    if (insights.topics.size >= 2) {
        Text("Mostly about: " + insights.topics.joinToString(", "), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (insights.followUps.isNotEmpty()) {
        Heading("To follow up")
        insights.followUps.forEach { TimedLine(it.startMs, it.text, canSeek, onSeek) }
    }
    if (insights.details.isNotEmpty()) {
        Heading("Mentioned")
        SelectionContainer { Text(insights.details.joinToString(" · "), style = MaterialTheme.typography.bodyMedium) }
    }
}

/** While the recording plays, tapping a line jumps to it. */
@Composable
private fun TimedLine(startMs: Long, text: String, canSeek: Boolean, onSeek: (Long) -> Unit) {
    Row(Modifier.fillMaxWidth().then(if (canSeek) Modifier.clickable { onSeek(startMs) } else Modifier),
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(Transcript.clock(startMs), Modifier.widthIn(min = 40.dp), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

private const val SHORT_LINES = 6

/** Settings > Transcripts. */
@Composable
internal fun TranscriptSettings(
    card: @Composable (title: String, content: @Composable () -> Unit) -> Unit,
    toggle: @Composable (title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var on by remember { mutableStateOf(Transcripts.isOn(context)) }
    var automatic by remember { mutableStateOf(Transcripts.automatic(context)) }
    var mobile by remember { mutableStateOf(Transcripts.mobileData(context)) }
    var language by remember { mutableStateOf(Transcripts.language(context)) }
    val state by remember { TranscriptModelWorker.states(context) }.collectAsState(null)
    var removed by remember { mutableIntStateOf(0) }
    var ready by remember { mutableStateOf(TranscriptModelStore.ready(context)) }
    LaunchedEffect(state, removed) { ready = withContext(Dispatchers.IO) { TranscriptModelStore.ready(context) } }
    fun change(action: () -> Unit) { scope.launch(Dispatchers.IO) { action() } }

    card("Calls into text") {
        toggle("Write down calls", "Turns recordings into text you can read and search.", on) {
            on = it
            change { if (it) Transcripts.turnOn(context) else Transcripts.turnOff(context) }
        }
        val status = if (ready) "Ready. Works without internet." else when (val now = state) {
            is ModelState.Downloading -> "Downloading the speech model, ${(now.part * 100).toInt()}%"
            is ModelState.Failed -> now.reason
            ModelState.Waiting -> if (mobile) "Waiting for an internet connection." else "Waiting for Wi-Fi to download the speech model."
            else -> "Needs one ${downloadSize(context)} download."
        }
        if (on || ready) Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        (state as? ModelState.Downloading)?.takeIf { on && !ready }?.let { now ->
            LinearProgressIndicator(progress = { now.part }, modifier = Modifier.fillMaxWidth())
        }
        if (on && state is ModelState.Failed) OutlinedButton(onClick = { change { TranscriptModelWorker.start(context, replace = true) } }) { Text("Try again") }
        if (on && !ready) toggle("Allow mobile data", "Otherwise the download waits for Wi-Fi.", mobile) {
            mobile = it
            change { Transcripts.setMobileData(context, it) }
        }
    }
    if (on) card("How it works") {
        toggle("Automatic", "New calls soon after they end, unless the battery is low. Older ones while the phone charges.", automatic) {
            automatic = it
            change { Transcripts.setAutomatic(context, it) }
        }
        HorizontalDivider()
        LanguageRow(language) { language = it; change { Transcripts.setLanguage(context, it) } }
    }
    Text("Everything happens on this phone: recordings and transcripts are never sent anywhere. A transcript can contain mistakes, " +
        "above all when people talk at the same time, the line is poor, or the language is Mauritian Creole. " +
        "Listen to the recording before you rely on it.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 8.dp))
    if (ready) TextButton(onClick = {
        on = false
        change { Transcripts.removeModel(context); removed++ }
    }) { Text("Remove the speech model (${downloadSize(context)})") }
    Text("Speech recognition: Whisper by OpenAI (MIT), sherpa-onnx (Apache 2.0), Silero VAD (MIT).",
        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 8.dp))
}

@Composable
private fun LanguageRow(value: SpokenLanguage, onChange: (SpokenLanguage) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).clickable { open = true }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Language spoken", style = MaterialTheme.typography.bodyLarge)
            Text(if (value == SpokenLanguage.AUTO) "Automatic, also when a call mixes languages" else value.label,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.Rounded.ChevronRight, contentDescription = "Choose language")
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            SpokenLanguage.entries.forEach { choice ->
                DropdownMenuItem(text = { Text(choice.label) }, onClick = { open = false; onChange(choice) })
            }
        }
    }
}
