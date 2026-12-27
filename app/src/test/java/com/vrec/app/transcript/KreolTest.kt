package com.vrec.app.transcript

import com.vrec.app.ui.TranscriptLabels
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPOutputStream

class KreolTest {
    @get:Rule val folder = TemporaryFolder()

    private val signs = listOf("<s>", "▁", "'", "-") + ('a'..'z').map { it.toString() } + listOf("é", "<unused31>")
    private val tokens = signs.withIndex().joinToString("\n", postfix = "\n") { (i, sign) -> "$sign $i" }
    private val letters = KreolLetters.parse(tokens)!!

    /** One row per character: '_' is silence. Each can name a second sign that is almost as likely. */
    private fun scores(vararg frames: Pair<Char, Char?>): FloatArray = FloatArray(frames.size * signs.size) { -20f }.also { all ->
        fun index(c: Char) = if (c == '_') 0 else if (c == ' ') 1 else signs.indexOf(c.toString())
        frames.forEachIndexed { row, (first, second) ->
            all[row * signs.size + index(first)] = 5f
            second?.let { all[row * signs.size + index(it)] = 4.8f }
        }
    }
    private fun scores(text: String) = scores(*text.map { it to null }.toTypedArray())
    private fun KreolDecoder.read(text: String) = decode(scores(text), text.length)

    /** The same format as the published tool writes: words, pairs and triples with their counts. */
    private fun wordFile(vararg sentences: String, name: String = "w.lm", cut: Int = 0): File {
        val lines = sentences.map { listOf("<s>", "<s>") + it.split(' ') + "</s>" }
        val words = listOf("<s>") + lines.flatMap { it.drop(2) }.toSortedSet()
        val size = words.size.toLong()
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        fun number(value: Long) { var n = value; while (n > 127) { out.write((n and 127 or 128).toInt()); n = n shr 7 }; out.write(n.toInt()) }
        fun rows(keys: List<Long>) {
            val counts = keys.groupingBy { it }.eachCount().toSortedMap()
            number(counts.size.toLong())
            var last = 0L
            counts.forEach { (key, count) -> number(key - last); number(count.toLong()); last = key }
        }
        out.writeBytes("VKLM1"); out.writeFloat(0.3f); out.writeFloat(2.5f); out.writeInt(words.size)
        words.forEach { word ->
            out.write(word.toByteArray().size); out.write(word.toByteArray())
            number(lines.sumOf { line -> line.drop(2).count { it == word } }.toLong())
        }
        fun id(word: String) = words.indexOf(word).toLong()
        rows(lines.flatMap { it.drop(1).zipWithNext { a, b -> id(a) * size + id(b) } })
        rows(lines.flatMap { it.windowed(3) { (a, b, c) -> (id(a) * size + id(b)) * size + id(c) } })
        val packed = ByteArrayOutputStream().also { GZIPOutputStream(it).use { gz -> gz.write(bytes.toByteArray()) } }.toByteArray()
        return File(folder.root, name).apply { writeBytes(packed.copyOf(packed.size - cut)) }
    }

    // --- From sounds to words ---

    @Test fun heldLettersCountOnceAndAPauseSeparatesThem() {
        val decoder = KreolDecoder(letters, null)
        assertEquals("mo ale", decoder.read("mm_oo   aallle__"))
        assertEquals("ball", decoder.read("bal_l"))
        assertEquals("", decoder.read("____"))
        assertEquals("", decoder.decode(FloatArray(0), 0))
        assertEquals("mo", decoder.read("  _mo_  "))
    }

    @Test fun knownWordsWinOverSoundsThatOnlyResembleThem() {
        val frames = arrayOf('m' to null, 'o' to null, ' ' to null, 'b' to 'p', 'e' to null, ' ' to null, 'a' to null, 'l' to null, 'e' to null)
        assertEquals("mo be ale", KreolDecoder(letters, null).decode(scores(*frames), frames.size))
        val words = KreolWords.read(wordFile("mo pe ale", "li pe vini", "to pe ale"))
        assertEquals("mo pe ale", KreolDecoder(letters, words).decode(scores(*frames), frames.size))
    }

    @Test fun clearlySpokenUnknownWordsAreKept() {
        val words = KreolWords.read(wordFile("mo pe ale", "li pe vini"))
        assertEquals("mo pe naresh", KreolDecoder(letters, words).read("mo pe naresh"))
    }

    @Test fun apostrophesStayInTheTextAndCountAsTwoWords() {
        assertEquals(listOf("mo", "nn", "ale"), KreolDecoder.pieces("mo'nn alé"))
        val words = KreolWords.read(wordFile("mo nn ale"))
        assertEquals("mo'nn ale", KreolDecoder(letters, words).read("mo'n_n ale"))
    }

    @Test fun usualWordOrderIsMoreLikely() {
        val words = KreolWords.read(wordFile("mo pe ale", "mo pe vini", "li pe ale"))
        fun score(vararg w: String) = words.score(words.id(w[0]), words.id(w[1]), words.id(w[2]), w[2].length)
        assertTrue(score("mo", "pe", "ale") > score("pe", "mo", "ale"))
        assertTrue(score("mo", "pe", "ale") > score("mo", "pe", "nowhere"))
        assertTrue(score("mo", "pe", "xx") > score("mo", "pe", "xxxxxxxx"))
        assertEquals(KreolWords.UNKNOWN, words.id("nowhere"))
    }

    // --- Files the person imports ---

    @Test fun filesAreRecognisedByWhatTheyContain() {
        fun file(name: String, bytes: ByteArray) = File(folder.root, name).apply { writeBytes(bytes) }
        assertEquals(KreolPart.LETTERS, KreolFiles.recognise(file("anything", tokens.toByteArray())))
        assertEquals(KreolPart.WORDS, KreolFiles.recognise(wordFile("mo pe ale", name = "tokens.txt")))
        val model = ByteArray(20_000) { 1 } + "VREC Kreol Morisien".toByteArray()
        assertEquals(KreolPart.MODEL, KreolFiles.recognise(file("m", model)))
        // Broken off, another model, another text, nothing at all.
        assertNull(KreolFiles.recognise(file("m2", model.copyOf(model.size - 1))))
        assertNull(KreolFiles.recognise(wordFile("mo pe ale", "li pe vini", name = "w2", cut = 12)))
        assertNull(KreolFiles.recognise(file("t", "hello 0\nworld 1\n".toByteArray())))
        assertNull(KreolFiles.recognise(file("e", ByteArray(0))))
        assertThrows(IOException::class.java) { KreolWords.read(file("z", ByteArrayOutputStream().also { GZIPOutputStream(it).use { gz -> gz.write("WRONG".toByteArray()) } }.toByteArray())) }
    }

    @Test fun lettersMustBeCompleteAndInOrder() {
        assertEquals(signs.size, letters.size)
        assertEquals(' ', letters.at(1))
        assertNull(letters.at(0))
        assertNull(letters.at(signs.lastIndex))
        assertNull(KreolLetters.parse(tokens.replace("a 4\n", "")))
        assertNull(KreolLetters.parse(""))
    }

    @Test fun importSaysWhatIsStillNeeded() {
        val all = KreolPart.entries.toSet()
        assertEquals("Imported.", KreolImport.message(all, emptySet()))
        assertTrue("tokens.txt" in KreolImport.message(setOf(KreolPart.MODEL), setOf(KreolPart.LETTERS, KreolPart.WORDS)))
        assertTrue("spelling" in KreolImport.message(setOf(KreolPart.MODEL, KreolPart.LETTERS), setOf(KreolPart.WORDS)))
        assertTrue("Google Drive" in TranscriptLabels.kreol(all, voiceReady = false))
        assertTrue("download" in TranscriptLabels.kreol(emptySet(), voiceReady = false))
        assertEquals("Ready. Works without internet.", TranscriptLabels.kreol(emptySet(), voiceReady = true))
        assertTrue("Import" in TranscriptLabels.waiting(false, TranscriptTurn.NOW, 0f, kreol = true))
    }

    @Test fun defaultFolderIsAValidDriveId() {
        assertNotNull(KreolLink.parse("https://drive.google.com/drive/folders/${KreolLink.DEFAULT_FOLDER}"))
    }

    @Test fun onlyDriveFolderLinksAreAccepted() {
        val id = "1AbCdEfGhIjKlMnOpQrStUvWxYz_-012345"
        listOf("https://drive.google.com/drive/folders/$id", " https://drive.google.com/drive/folders/$id?usp=sharing\n",
            "https://drive.google.com/drive/u/0/folders/$id", "https://drive.google.com/drive/mobile/folders/$id?usp=drive_link").forEach {
            assertEquals(it, id, KreolLink.parse(it))
        }
        listOf("", "hello", id, "http://drive.google.com/drive/folders/$id", "https://drive.google.com.example.com/drive/folders/$id",
            "https://example.com/?u=https://drive.google.com/drive/folders/$id", "https://drive.google.com/file/d/$id/view").forEach {
            assertNull(it, KreolLink.parse(it))
        }
    }

    @Test fun findsTheModelInTheFolder() {
        fun entry(id: Char, name: String) = "<div class=\"flip-entry\" id=\"entry-${id.toString().repeat(33)}\" tabindex=\"0\"><div>\n<img alt=\"\"/></div>" +
            "<div class=\"flip-entry-title\">$name</div></div>"
        val files = KreolLink.files(entry('a', "best.pt") + entry('b', "kreol-words.lm") + entry('c', "model.int8.onnx") + entry('d', "tokens.txt"))
        assertEquals("c".repeat(33), files[KreolPart.MODEL])
        assertEquals("d".repeat(33), files[KreolPart.LETTERS])
        assertEquals("b".repeat(33), files[KreolPart.WORDS])
        assertTrue(KreolLink.files("<html>Sign in</html>").isEmpty())
    }

    @Test fun onlyPhonesWithRoomForItGetKreol() {
        assertTrue(TranscriptModel.kreolFits(5_700_000_000, is64Bit = true))
        assertFalse(TranscriptModel.kreolFits(3_700_000_000, is64Bit = true))
        assertFalse(TranscriptModel.kreolFits(12_000_000_000, is64Bit = false))
        assertEquals(SpokenLanguage.KREOL, SpokenLanguage.byCode("mfe"))
        assertEquals(TranscriptModel.KREOL, TranscriptModel.byId("kreol-ctc-int8"))
    }

    @Test fun loudnessIsEvenedOut() {
        val out = KreolWriter.evened(floatArrayOf(0.1f, 0.3f, 0.1f, 0.3f))
        assertArrayEquals(floatArrayOf(-1f, 1f, -1f, 1f), out, 0.01f)
        assertTrue(KreolWriter.evened(FloatArray(10)).all { it == 0f })
    }

    // --- Corrections ---

    private val written = Transcript(1, "kreol-ctc-int8", "mfe",
        listOf(TranscriptLine(0, 2_000, "Mo be ale"), TranscriptLine(2_000, 4_000, "Li vini")), 4_000, 4_000, true)

    @Test fun correctionsRememberWhatWasHeard() {
        val once = written.corrected(0, "  Mo pe   ale ")
        assertEquals("Mo pe ale", once.lines[0].text)
        assertEquals("Mo be ale", once.lines[0].heard)
        assertFalse(once.lines[1].corrected)
        assertEquals("Mo be ale", once.corrected(0, "Mo pe al lakaz").lines[0].heard)
        // Back to how it was is not a correction, and neither is saving without a change.
        assertEquals(written, once.corrected(0, "Mo be ale"))
        assertEquals(written, written.corrected(1, "Li vini "))
        assertEquals(listOf("Li vini"), written.corrected(0, " ").lines.map { it.text })
    }

    @Test fun correctionsSurviveBeingSavedAndOldTranscriptsStillOpen() {
        val changed = written.corrected(0, "Mo pe ale")
        assertEquals(changed, Transcript.fromJson(changed.toJson()))
        assertEquals(written, Transcript.fromJson(written.toJson()))
        assertFalse(Transcript.fromJson(written.toJson())!!.lines.any { it.corrected })
    }

    // --- Training data ---

    @Test fun clipsAreCutAtTheRightPlaceWhateverTheChunks() {
        val audio = FloatArray(16_000) { it.toFloat() }
        for (chunk in listOf(7, 1_000, 16_000)) {
            val clips = mutableMapOf<Int, FloatArray>()
            val cutter = ClipCutter(listOf(500L to 700L, -100L to 100L, 600L to 5_000L)) { index, samples -> clips[index] = samples }
            audio.toList().chunked(chunk).forEach { cutter.add(0L, it.toFloatArray()) }
            assertFalse(cutter.finished)
            cutter.finish()
            assertTrue(cutter.finished)
            assertArrayEquals(audio.copyOfRange(8_000, 11_200), clips[0], 0f)
            assertArrayEquals(audio.copyOfRange(0, 1_600), clips[1], 0f)
            assertArrayEquals(audio.copyOfRange(9_600, 16_000), clips[2], 0f)
        }
    }

    @Test fun clipsAreOrdinarySoundFiles() {
        val wav = ByteBuffer.wrap(TranscriptTraining.wav(floatArrayOf(0f, 1f, -2f))).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(50, wav.capacity())
        assertEquals("RIFF", String(wav.array(), 0, 4))
        assertEquals("WAVE", String(wav.array(), 8, 4))
        assertEquals(16_000, wav.getInt(24))
        assertEquals(6, wav.getInt(40))
        assertEquals(listOf<Short>(0, 32767, -32767), listOf(wav.getShort(44), wav.getShort(46), wav.getShort(48)))
        assertEquals("\"li dir \"\"wi\"\", apre\"", TranscriptTraining.quoted("li dir \"wi\", apre"))
        assertEquals("1 corrected line from 1 call", TranscriptLabels.training(TranscriptTraining.Count(1, 1)))
    }

    // --- Kreol key points ---

    @Test fun findsPromisesInKreol() {
        val lines = listOf("Bonzour ki manyer", "Mo pou avoy twa larzan dime gramatin", "Pa bliye telefonn garaz lindi", "Lapli pe tonbe isi")
            .mapIndexed { i, text -> TranscriptLine(i * 4_000L, i * 4_000L + 3_000, text) }
        val read = CallInsightsReader.read(lines)
        assertEquals(listOf(lines[1].text, lines[2].text), read.followUps.map { it.text })
        assertNotNull(CallInsightsReader.headline(read))
    }

    @Test fun theModelLibraryStaysWithoutTelemetry() {
        fun read(path: String) = listOf(File(path), File("../$path")).first { it.isFile }.readText()
        assertTrue(read("app/build.gradle.kts").contains("\"com.microsoft.onnxruntime:onnxruntime-android:1.22.0\""))
        assertTrue(read(".github/dependabot.yml").contains("com.microsoft.onnxruntime:onnxruntime-android"))
        assertTrue(read("app/proguard-rules.pro").contains("-keep class ai.onnxruntime.** { *; }"))
    }
}
