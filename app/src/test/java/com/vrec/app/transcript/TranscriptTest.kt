package com.vrec.app.transcript

import android.media.AudioManager
import android.os.PowerManager
import androidx.work.WorkInfo
import com.vrec.app.ui.TranscriptLabels
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class TranscriptTest {
    @get:Rule val folder = TemporaryFolder()

    private fun line(text: String, start: Long = 0, end: Long = start + 4_000) = TranscriptLine(start, end, text)
    private fun transcript(vararg lines: TranscriptLine, complete: Boolean = true) =
        Transcript(1234, "whisper-base-int8", "fr", lines.toList(), 5_000, 10_000, complete)

    // --- Saving and searching ---

    @Test fun survivesBeingSaved() {
        val original = transcript(line("Bonjour \"Marie\""), line("À demain", 4_000), complete = false).copy(workMs = 77)
        assertEquals(original, Transcript.fromJson(original.toJson()))
        assertEquals(0.5f, original.progress, 0.001f)
        val failed = original.copy(complete = true, failure = "No")
        assertEquals("No", Transcript.fromJson(failed.toJson())?.failure)
        assertNull(Transcript.fromJson("{\"schema\":1}"))
        assertNull(Transcript.fromJson("half a fi"))
    }

    @Test fun searchIgnoresCaseAndAccents() {
        val call = transcript(line("La réunion est reportée"))
        assertTrue(call.contains("REUNION"))
        assertTrue(call.contains("réunion"))
        assertFalse(call.contains("budget"))
    }

    @Test fun exportsWithTimes() {
        assertEquals("[0:03] Hello\n[1:01:05] Bye", transcript(line("Hello", 3_000), line("Bye", 3_665_000)).export())
    }

    // --- Cleaning up what the model writes ---

    @Test fun soundsAndInventedCaptionsAreNotSpeech() {
        listOf("[Music]", "(phone ringing)", "♪ ♪", "...", "Thanks for watching!", "Sous-titres réalisés par la communauté").forEach {
            assertEquals(it, "", TranscriptText.clean(it))
        }
        assertEquals("Hello there.", TranscriptText.clean("  [noise] Hello   there. "))
    }

    @Test fun stuckRepetitionIsCutButRealRepetitionStays() {
        assertEquals("I know I know", TranscriptText.clean("I know I know I know I know I know I know"))
        assertEquals("yes, yes, see you", TranscriptText.clean("yes, yes, yes, yes, yes, see you"))
        assertEquals("No no no, wait", TranscriptText.clean("No no no, wait"))
    }

    // --- Key points, follow-ups, numbers ---

    private val call = listOf(
        line("Hello. Hi, how are you?"),
        line("I'm calling about the kitchen renovation. The renovation quote came to Rs 45,000 for the cabinets.", 4_000),
        line("Okay. The cabinets are oak, and the kitchen tiles are included.", 9_000),
        line("I will send you the new quote tomorrow at 10:30. You can reach me on 5123 4567.", 14_000),
        line("Thank you. Bye.", 20_000),
    )

    @Test fun picksWhatTheCallWasAbout() {
        val read = CallInsightsReader.read(call)
        assertTrue(read.summary.toString(), read.summary.any { "renovation" in it })
        assertTrue(read.summary.size in 1..3)
        assertTrue(read.topics.toString(), read.topics.containsAll(listOf("kitchen", "renovation", "cabinets")))
        assertTrue(read.summary.none { it.startsWith("Hello") || it.startsWith("Thank") })
        // It quotes the call and never writes a sentence nobody said.
        val said = call.joinToString(" ") { it.text }
        assertTrue((read.summary + read.followUps.map { it.text }).all { it in said })
    }

    @Test fun findsPromisesWithTheirPlaceInTheCall() {
        val follow = CallInsightsReader.read(call).followUps.single()
        assertEquals("I will send you the new quote tomorrow at 10:30.", follow.text)
        assertEquals(14_000L, follow.startMs)
        val french = CallInsightsReader.read(listOf(line("Bonjour. Je vais t'envoyer le dossier demain. Il fait beau."), line("N'oubliez pas d'appeler le garage.")))
        assertEquals(listOf("Je vais t'envoyer le dossier demain.", "N'oubliez pas d'appeler le garage."), french.followUps.map { it.text })
        assertTrue(CallInsightsReader.read(listOf(line("The weather will be nice. I was at the beach."))).followUps.isEmpty())
    }

    @Test fun listsAmountsNumbersAndTimes() {
        val details = CallInsightsReader.read(call + line("Write to Sales@Example.com, it is 20 euros less.", 25_000)).details
        assertTrue(details.toString(), details.containsAll(listOf("Rs 45,000", "5123 4567", "10:30", "sales@example.com", "20 euros")))
    }

    @Test fun shortOrEmptyCallsGiveNothingInvented() {
        assertTrue(CallInsightsReader.read(emptyList()).isEmpty)
        assertTrue(CallInsightsReader.read(listOf(line("Hello? Hello. Bye."))).isEmpty)
        assertNull(CallInsightsReader.headline(CallInsightsReader.read(emptyList())))
        val long = CallInsights(listOf("word ".repeat(60).trim()), emptyList(), emptyList(), emptyList())
        val headline = CallInsightsReader.headline(long)!!
        assertTrue(headline.length <= 111 && headline.endsWith("word…"))
    }

    // --- Audio ---

    private fun tone(rate: Int, hz: Double, seconds: Double, channels: Int = 1) =
        FloatArray((rate * seconds).toInt() * channels) { sin(2 * PI * hz * (it / channels) / rate).toFloat() }

    private fun convert(input: FloatArray, rate: Int, channels: Int, chunk: Int): FloatArray {
        val samples = SpeechSamples(rate, channels)
        return input.toList().chunked(chunk).flatMap { samples.add(it.toFloatArray()).toList() }.toFloatArray()
    }

    @Test fun everyPhoneRateBecomesTheSameSound() {
        val expected = tone(16_000, 300.0, 0.5)
        for ((rate, channels) in listOf(48_000 to 1, 44_100 to 1, 8_000 to 1, 16_000 to 2, 48_000 to 2)) {
            val out = convert(tone(rate, 300.0, 0.5, channels), rate, channels, 960 * channels)
            assertTrue("$rate/$channels gave ${out.size}", abs(out.size - expected.size) <= 4)
            val worst = (0 until minOf(out.size, expected.size)).maxOf { abs(out[it] - expected[it]) }
            assertTrue("$rate/$channels is off by $worst", worst < 0.13f)
        }
    }

    @Test fun chunkSizeDoesNotChangeTheResult() {
        val input = tone(44_100, 440.0, 0.3)
        assertArrayEquals(convert(input, 44_100, 1, input.size), convert(input, 44_100, 1, 441), 1e-4f)
    }

    @Test fun soundsAboveWhatSpeechNeedsDoNotFoldBack() {
        val out = convert(tone(48_000, 15_000.0, 0.2), 48_000, 1, 960)
        assertTrue(out.maxOf { abs(it) } < 0.4f)
    }

    @Test fun faintVoicesAreRaisedAndLoudOnesLeftAlone() {
        val loud = floatArrayOf(0.5f, -0.2f)
        assertSame(loud, SpeechEngine.louder(loud))
        assertEquals(0.6f, SpeechEngine.louder(floatArrayOf(0.1f, -0.05f))[0], 0.001f)
        assertEquals(0.16f, SpeechEngine.louder(floatArrayOf(0.02f))[0], 0.001f)
        val silence = floatArrayOf(0.0002f)
        assertSame(silence, SpeechEngine.louder(silence))
    }

    // --- When and how ---

    @Test fun neverWorksDuringACallOrOnAHotPhone() {
        for (mode in listOf(AudioManager.MODE_RINGTONE, AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION))
            assertFalse(TranscriptTiming.goodMoment(mode, 0, asked = true))
        assertTrue(TranscriptTiming.goodMoment(AudioManager.MODE_NORMAL, PowerManager.THERMAL_STATUS_LIGHT, asked = false))
        assertFalse(TranscriptTiming.goodMoment(AudioManager.MODE_NORMAL, PowerManager.THERMAL_STATUS_MODERATE, asked = false))
        assertTrue(TranscriptTiming.goodMoment(AudioManager.MODE_NORMAL, PowerManager.THERMAL_STATUS_MODERATE, asked = true))
        assertFalse(TranscriptTiming.goodMoment(AudioManager.MODE_NORMAL, PowerManager.THERMAL_STATUS_SEVERE, asked = true))
    }

    @Test fun backgroundWorkUsesFewerCores() {
        assertEquals(2, TranscriptTiming.threads(8, asked = false))
        assertEquals(4, TranscriptTiming.threads(8, asked = true))
        assertEquals(1, TranscriptTiming.threads(2, asked = false))
        assertEquals(1, TranscriptTiming.threads(2, asked = true))
    }

    @Test fun requestsSurviveARestartAndGiveUpInTheEnd() {
        val request = TranscriptRequest("a.ogg", TranscriptTurn.NEW, "whisper-tiny-int8", "", tries = 2)
        assertEquals(request, TranscriptRequest.fromJson("a.ogg", request.toJson()))
        assertFalse(request.hopeless)
        assertTrue(request.copy(tries = 3).hopeless)
        assertNull(TranscriptRequest.fromJson("a.ogg", ""))
        assertEquals(3, TranscriptTurn.entries.map { it.jobId }.toSet().size)
    }

    // --- The model ---

    @Test fun smallPhonesGetTheSmallModel() {
        assertEquals(TranscriptModel.TINY, TranscriptModel.forMemory(2_900_000_000))
        assertEquals(TranscriptModel.BASE, TranscriptModel.forMemory(5_700_000_000))
        assertTrue(TranscriptModel.TINY.totalBytes < TranscriptModel.BASE.totalBytes)
        TranscriptModel.entries.forEach { model ->
            assertEquals(model, TranscriptModel.byId(model.id))
            // The Kreol model itself is imported, so only the voice detector is downloaded for it.
            assertEquals(if (model == TranscriptModel.KREOL) 1 else 4, model.files.map { it.name }.toSet().size)
            model.files.forEach { file ->
                assertTrue(file.url.startsWith("https://"))
                assertTrue((file.sha256 ?: file.gitBlob)!!.matches(Regex("[0-9a-f]+")))
                assertEquals(if (file.sha256 != null) 64 else 40, (file.sha256 ?: file.gitBlob)!!.length)
            }
        }
    }

    @Test fun onlyTheExactFileIsAccepted() {
        val file = File(folder.root, "f").apply { writeText("hello\n") }
        val sha = "5891b5b522d5df086d0ff0b110fbd9d21bb4fc7163af34d08286a2e846f6be03"
        assertTrue(ModelFile("f", "https://x", 6, sha).matches(file))
        assertTrue(ModelFile("f", "https://x", 6, gitBlob = "ce013625030ba8dba906f756967f9e9ca394464a").matches(file))
        assertFalse(ModelFile("f", "https://x", 7, sha).matches(file))
        file.writeText("hellO\n")
        assertFalse(ModelFile("f", "https://x", 6, sha).matches(file))
    }

    @Test fun downloadStateIsSaidPlainly() {
        assertEquals(ModelState.Ready, ModelState.of(true, WorkInfo.State.SUCCEEDED, 0f, null))
        assertEquals(ModelState.Missing, ModelState.of(false, null, 0f, null))
        // The files were removed after an earlier download.
        assertEquals(ModelState.Missing, ModelState.of(false, WorkInfo.State.SUCCEEDED, 0f, null))
        assertEquals(ModelState.Waiting, ModelState.of(false, WorkInfo.State.ENQUEUED, 0f, null))
        assertEquals(ModelState.Downloading(0.4f), ModelState.of(false, WorkInfo.State.RUNNING, 0.4f, null))
        assertEquals(ModelState.Failed("Full"), ModelState.of(false, WorkInfo.State.FAILED, 0f, "Full"))
    }

    @Test fun detailsPageSaysWhatIsGoingOn() {
        assertTrue("download" in TranscriptLabels.waiting(false, TranscriptTurn.NOW, 0f))
        assertTrue("40%" in TranscriptLabels.waiting(true, TranscriptTurn.NOW, 0.4f))
        assertTrue("charges" in TranscriptLabels.waiting(true, TranscriptTurn.OLDER, 0f))
        assertNotNull(TranscriptLabels.finished(transcript()))
        assertNull(TranscriptLabels.finished(transcript(line("Hi"))))
    }

    @Test fun speechWorkStaysAwayFromTheRecorderAndTheInternet() {
        fun read(path: String) = listOf(File("app/src/main/$path"), File("src/main/$path")).first { it.isFile }.readText()
        val service = read("AndroidManifest.xml").substringAfter(".transcript.TranscriptService").substringBefore("/>")
        assertTrue(service.contains("android:process=\":transcribe\"") && service.contains("android:exported=\"false\""))
        assertTrue(read("java/com/vrec/app/VrecApp.kt").contains("if (inTranscriptProcess()) return"))
        // Quit leaves nothing running.
        assertTrue(read("java/com/vrec/app/MainActivity.kt").contains("Transcripts.rest(app)"))
        // The two model downloads are the only code here that opens a connection, and they only read.
        val sources = listOf(File("app/src/main/java/com/vrec/app/transcript"), File("src/main/java/com/vrec/app/transcript"))
            .first { it.isDirectory }.listFiles()!!.filter { it.name !in listOf("TranscriptModelStore.kt", "KreolLink.kt") }
        assertTrue(sources.size >= 6)
        sources.forEach { assertFalse(it.name, Regex("java\\.net|openConnection|Socket|WebView").containsMatchIn(it.readText())) }
        assertFalse(read("java/com/vrec/app/transcript/TranscriptModelStore.kt").contains("doOutput"))
        assertFalse(Regex("doOutput|requestMethod|outputStream").containsMatchIn(read("java/com/vrec/app/transcript/KreolLink.kt")))
    }
}
