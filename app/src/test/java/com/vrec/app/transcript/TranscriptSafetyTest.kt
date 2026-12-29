package com.vrec.app.transcript

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.random.Random

/** Runs the real writer and the real files. Only the speech model and the audio decoder are stand-ins. */
class TranscriptSafetyTest {
    @get:Rule val folder = TemporaryFolder()

    private lateinit var library: File
    private lateinit var trash: File
    private lateinit var root: File
    private lateinit var files: TranscriptFiles
    private val model = TranscriptModel.BASE

    /** Called before each stretch of speech is recognized, with its number: where a person can interfere. */
    @Volatile private var meanwhile: (Int) -> Unit = {}
    private val opened = mutableListOf<String>()

    @Before fun folders() {
        library = folder.newFolder("recordings")
        trash = File(library, ".trash")
        root = File(folder.root, "transcripts")
        files = TranscriptFiles(root, library, trash)
    }

    private fun record(name: String = CALL, bytes: Int = 500) = File(library, name).apply { writeBytes(ByteArray(bytes)) }

    private fun request(name: String = CALL, turn: TranscriptTurn = TranscriptTurn.NOW, language: String = "en") =
        TranscriptRequest(name, turn, model.id, language)

    private fun ask(name: String = CALL, turn: TranscriptTurn = TranscriptTurn.NOW, language: String = "en") =
        files.askAgain(name) { request(name, turn, language) }

    private fun moveToTrash(name: String = CALL) {
        trash.mkdirs()
        assertTrue(File(library, name).renameTo(File(trash, name)))
    }

    private fun restore(name: String = CALL) = assertTrue(File(trash, name).renameTo(File(library, name)))

    /** What "Delete forever" does: the audio first, then everything that belongs to it. */
    private fun deleteForever(name: String = CALL) {
        assertTrue(File(trash, name).delete())
        files.recordingDeleted(name)
    }

    private fun left(): List<String> = folder.root.walk().filter { it.isFile && it.name != ".lock" }.map { it.name }.sorted().toList()

    private fun transcript(name: String = CALL) = files.transcript(name, File(library, name).length())

    /** Ten seconds of speech in each second of sound, numbered so that a lost or doubled one shows. */
    private inner class Sound(private val file: File) : CallSound {
        override fun durationMs() = STRETCHES * 10_000L
        override fun read(fromMs: Long, use: (Long, FloatArray) -> Boolean): Boolean {
            if (!file.isFile) throw IOException("gone")
            for (part in (fromMs / 10_000).toInt() until STRETCHES)
                if (!use(fromMs, FloatArray(1) { part.toFloat() })) return false
            return true
        }
    }

    private inner class Model(private val language: String) : Speech {
        private val waiting = ArrayDeque<Int>()
        private var first = -1
        override val speaking = false
        override val nothingWaiting get() = waiting.isEmpty()
        override fun reset() { waiting.clear(); first = -1 }
        override fun listen(samples: FloatArray) { samples.forEach { if (first < 0) first = it.toInt(); waiting += it.toInt() } }
        override fun finish() = Unit
        override fun next(): Speech.Heard? {
            val part = waiting.removeFirstOrNull() ?: return null
            meanwhile(part)
            val rate = SpeechSamples.RATE * 10L
            return Speech.Heard((part - first) * rate, (part - first + 1) * rate, "$language word$part")
        }
        override fun close() = Unit
    }

    private fun writer(files: TranscriptFiles = this.files) = TranscriptWriter(files, ready = { true }, usualModel = { model },
        goodMoment = { true }, openSound = { Sound(it) },
        openSpeech = { _, language, _ -> synchronized(opened) { opened += language }; Model(language) }, announce = {}, note = { _, _ -> })

    private fun run(turn: TranscriptTurn = TranscriptTurn.NOW, stop: () -> Boolean = { false }) = writer().work(turn, stop)

    private fun once(part: Int, act: () -> Unit) {
        var done = false
        meanwhile = { if (it == part && !done) { done = true; act() } }
    }

    private fun assertWhole(name: String = CALL, language: String = "en") {
        val written = transcript(name)
        assertNotNull("$name has no transcript", written)
        assertNull(written!!.failure)
        assertTrue(written.complete)
        assertEquals(language, written.language)
        assertEquals((0 until STRETCHES).map { "$language word$it" }, written.lines.map { it.text })
        assertEquals((0 until STRETCHES).map { it * 10_000L }, written.lines.map { it.startMs })
        assertNull(files.request(name))
    }

    @Test fun aCallIsWrittenDownOnce() {
        record(); assertTrue(ask())
        assertFalse(run())
        assertWhole()
    }

    // --- The two findings ---

    @Test fun aRecordingDeletedForeverWhileItIsBeingWrittenLeavesNothingBehind() {
        for (part in 0 until STRETCHES) {
            record(); assertTrue(ask())
            once(part) { moveToTrash(); deleteForever() }
            assertFalse("The run ends by itself", run())
            assertEquals("Deleted at stretch $part", emptyList<String>(), left())
        }
    }

    @Test fun aRecordingDeletedAfterItsLastWordIsNotSavedAsFinished() {
        record(); assertTrue(ask())
        val claimed = files.claim(files.next(TranscriptTurn.NOW)!!)!!
        val done = Transcript(500, model.id, "en", listOf(TranscriptLine(0, 1, "word")), 1, 1, complete = true)
        moveToTrash(); deleteForever()
        assertEquals(Saved.OUTDATED, files.save(claimed, done))
        assertEquals(emptyList<String>(), left())
    }

    @Test fun anotherLanguageHalfwayStartsOverInThatLanguage() {
        for (part in 0 until STRETCHES) {
            record(); assertTrue(ask())
            once(part) { files.changeLanguage("fr") }
            assertFalse(run())
            assertWhole(language = "fr")
        }
    }

    @Test fun anotherLanguageWhileTheWorkIsStoppedNeverGoesOnWithTheOldLines() {
        record(); assertTrue(ask())
        meanwhile = { if (it == 3) throw OutOfMemoryError("The process ended") }
        runCatching { run() }
        assertEquals(3, transcript()!!.lines.size)
        meanwhile = {}
        files.changeLanguage("fr")
        assertNull("Lines in the old language are not shown while it starts over", transcript())
        assertFalse(run())
        assertWhole(language = "fr")
    }

    @Test fun unfinishedLinesFromBeforeTheUpdateAreNotMixedEither() {
        // 9.2 changed the request but left the transcript that had been started.
        record()
        File(root, "queue").mkdirs()
        File(root, "queue/$CALL.job").writeText(request(language = "fr").toJson().replace(Regex(",?\"id\":\"\""), ""))
        File(root, "$CALL.json").writeText(
            Transcript(500, model.id, "en", listOf(TranscriptLine(0, 10_000, "en word0")), 10_000, 60_000, false).toJson())
        assertFalse(run())
        assertWhole(language = "fr")
    }

    @Test fun aFinishedTranscriptKeepsItsLanguage() {
        record(); ask(); run()
        files.changeLanguage("fr")
        assertWhole(language = "en")
    }

    // --- The same kind of race close by ---

    @Test fun askingAgainWhileItIsBeingWrittenGivesTheNewOne() {
        record(); assertTrue(ask(turn = TranscriptTurn.OLDER))
        once(2) { assertTrue(ask(language = "fr")) }
        assertFalse("The older work stops for the new request", run(TranscriptTurn.OLDER))
        assertEquals("fr", files.request(CALL)?.language)
        assertNull(transcript())
        assertFalse(run(TranscriptTurn.NOW))
        assertWhole(language = "fr")
    }

    @Test fun askingAgainInTheSameWayAlsoStartsOver() {
        record(); assertTrue(ask())
        var seen = 0
        meanwhile = { seen++; if (seen == 3) assertTrue(ask()) }
        assertFalse(run())
        assertWhole()
        assertEquals("Three stretches, then all of them again", 3 + STRETCHES, seen)
    }

    @Test fun ofTwoRunsForOneRecordingOnlyTheLastMaySave() {
        record(); assertTrue(ask())
        var second: Boolean? = null
        once(2) { second = writer().work(TranscriptTurn.NOW) { false } }
        assertFalse(run())
        assertEquals(false, second)
        assertWhole()
    }

    @Test fun inTheTrashItWaitsAndRestoringGoesOnWhereItStopped() {
        record(); record("b.ogg"); assertTrue(ask()); assertTrue(ask("b.ogg"))
        val written = mutableListOf<Int>()
        meanwhile = { written += it; if (it == 2 && File(library, CALL).isFile && transcript("b.ogg")?.complete == true) moveToTrash() }
        assertFalse("Nothing else is left to do", run())
        assertWhole("b.ogg")
        assertEquals(emptySet<TranscriptTurn>(), files.turns())
        assertNull(files.next(TranscriptTurn.NOW))
        files.prune()
        restore()
        assertEquals(2, transcript()!!.lines.size)
        assertEquals(setOf(TranscriptTurn.NOW), files.turns())
        assertEquals("Being in the trash is not a failed try", 0, files.request(CALL)!!.tries)
        written.clear()
        meanwhile = { written += it }
        assertFalse(run())
        assertWhole()
        assertEquals((2 until STRETCHES).toList(), written)
    }

    @Test fun aFailureAfterDeletingWritesNoFailureNote() {
        record(); assertTrue(ask())
        meanwhile = { if (it == 1) { moveToTrash(); deleteForever(); throw IllegalStateException("codec") } }
        assertFalse(run())
        assertEquals(emptyList<String>(), left())
    }

    @Test fun switchedOffHalfwayStaysOff() {
        record(); assertTrue(ask())
        once(2) { files.drop { true } }
        assertFalse(run())
        assertEquals("What was written so far stays", 2, transcript()!!.lines.size)
        assertNull(files.request(CALL))
    }

    @Test fun aRestartGoesOnWithoutLosingOrRepeatingAnything() {
        record(); assertTrue(ask())
        meanwhile = { if (it == 4) throw OutOfMemoryError("The process ended") }
        runCatching { run() }
        meanwhile = {}
        assertFalse(run())
        assertWhole()
    }

    @Test fun aStoppedJobKeepsItsPlaceAndItsTries() {
        record(); assertTrue(ask())
        assertTrue(run { (transcript()?.lines?.size ?: 0) >= 2 })
        assertEquals(2, transcript()!!.lines.size)
        assertEquals(0, files.request(CALL)!!.tries)
        assertFalse(run())
        assertWhole()
    }

    @Test fun aRestartBetweenTheLastTwoStepsDoesNotWriteItAgain() {
        record(); ask(); run()
        // The process ended after saving the transcript and before clearing the request.
        File(root, "queue/$CALL.job").writeText(request().copy(id = "old").toJson())
        opened.clear()
        assertFalse(run())
        assertWhole()
        assertEquals(emptyList<String>(), opened)
    }

    @Test fun aBrokenRecordingIsTriedThreeTimesAndThenSaysSo() {
        record(); assertTrue(ask())
        var tries = 0
        meanwhile = { if (it == 1) { tries++; throw IllegalStateException("codec") } }
        assertFalse(run())
        val failed = transcript()!!
        assertNotNull(failed.failure)
        assertEquals("The progress before the first failure doesn't count as a try", TranscriptRequest.MAX_TRIES + 1, tries)
        assertEquals(listOf("en word0"), failed.lines.map { it.text })
        assertNull(files.request(CALL))
    }

    @Test fun aFailureNoteNeverTakesLinesInAnotherLanguage() {
        record()
        assertTrue(ask(language = "fr"))
        File(root, "$CALL.json").writeText(
            Transcript(500, model.id, "en", listOf(TranscriptLine(0, 10_000, "en word0")), 10_000, 60_000, false).toJson())
        meanwhile = { throw IllegalStateException("codec") }
        assertFalse(run())
        assertEquals("fr", transcript()!!.language)
        assertEquals(emptyList<TranscriptLine>(), transcript()!!.lines)
    }

    // --- Asking ---

    @Test fun automaticWorkNeverReplacesWhatIsThere() {
        record()
        assertTrue(ask())
        val asked = files.request(CALL)
        assertFalse(files.askIfMissing(CALL) { request(turn = TranscriptTurn.OLDER) })
        assertEquals("A person's request isn't turned into later work", asked, files.request(CALL))
        run()
        assertFalse(files.askIfMissing(CALL) { request(turn = TranscriptTurn.OLDER) })
        assertWhole()
        record("b.ogg")
        assertFalse("Switched off meanwhile", files.askIfMissing("b.ogg") { null })
        assertTrue(files.askIfMissing("b.ogg") { request("b.ogg", TranscriptTurn.OLDER) })
    }

    @Test fun nothingCanBeAskedForARecordingThatIsGone() {
        record(); ask(); run()
        moveToTrash()
        val before = left()
        assertFalse("An open details page must not erase what the trash keeps", ask())
        assertFalse(files.askIfMissing(CALL) { request() })
        assertEquals(before, left())
        deleteForever()
        assertFalse(ask())
        assertFalse(files.askIfMissing(CALL) { request() })
        assertFalse(ask("../$CALL"))
        assertEquals(emptyList<String>(), left())
    }

    @Test fun everyRequestAndEveryStartIsItsOwn() {
        record(); ask()
        val first = files.request(CALL)!!
        ask()
        val second = files.request(CALL)!!
        assertNotEquals(first.id, second.id)
        assertNull("The first was replaced", files.claim(first))
        val mine = files.claim(second)!!
        assertNotEquals(second.id, mine.id)
        assertEquals(1, mine.tries)
        assertEquals(mine, TranscriptRequest.fromJson(CALL, mine.toJson()))
        files.giveUp(second); files.interrupted(second)
        assertEquals("Only the current run may change it", mine, files.request(CALL))
    }

    // --- Tidying up ---

    @Test fun tidyingUpAlsoFindsHalfWrittenFiles() {
        record(); ask(); run()
        File(root, "queue").mkdirs()
        listOf("gone.ogg.json", "gone2.ogg.json.new", "gone3.ogg.json.bak", "queue/gone4.ogg.job", "queue/gone5.ogg.job.new")
            .forEach { File(root, it).writeText("what was said") }
        files.prune()
        assertEquals(listOf(CALL, "$CALL.json"), left())
    }

    @Test fun storageThatCannotBeReadErasesNothing() {
        record(); ask(); run(); record("b.ogg"); ask("b.ogg")
        val away = File(folder.root, "away")
        assertTrue(library.renameTo(away))
        val before = left()
        files.prune()
        assertNull(files.next(TranscriptTurn.NOW))
        assertFalse(run())
        assertEquals(before, left())
        assertTrue(away.renameTo(library))
        assertFalse(run())
        assertWhole(); assertWhole("b.ogg")
    }

    @Test fun deletingTheOldCopyKeepsTheTranscriptOfTheOneBroughtBackFromABackup() {
        record(); moveToTrash()
        record(); ask(); run()
        deleteForever()
        assertWhole()
        // Other audio under the same name: the words belonged to the one that is gone.
        moveToTrash(); record(bytes = 900)
        deleteForever()
        assertEquals(listOf(CALL), left())
    }

    @Test fun theCopyFromBeforeAnInterruptedWriteStillCounts() {
        record(); ask(); run()
        val good = File(root, "$CALL.json")
        assertTrue(good.renameTo(File(root, "$CALL.json.bak")))
        good.writeText("{\"sch")
        assertWhole()
        moveToTrash(); deleteForever()
        assertEquals(emptyList<String>(), left())
    }

    @Test fun aStoppedRunStaysStoppedWhenTheJobStartsAgain() {
        val runs = JobRuns()
        val first = runs.start(1); val other = runs.start(2)
        runs.stop(1)
        val again = runs.start(1)
        assertTrue(first.stopped); assertFalse(again.stopped); assertFalse(other.stopped)
        val third = runs.start(1)
        assertTrue("Two runs of one job never go on together", again.stopped)
        runs.stopAll()
        assertTrue(third.stopped && other.stopped)
    }

    @Test fun aRequestMadeWhileTheLastRunEndsIsNotForgotten() {
        record(); ask()
        assertFalse(run())
        assertEquals(emptySet<TranscriptTurn>(), files.turns())
        // The run found nothing more to do, and before the job was over somebody tapped "Write again".
        ask()
        assertEquals(setOf(TranscriptTurn.NOW), files.turns())
        val service = listOf(File("app/src/main/java/com/vrec/app/transcript/TranscriptService.kt"),
            File("src/main/java/com/vrec/app/transcript/TranscriptService.kt")).first { it.isFile }.readText()
        val end = service.substringAfter("if (!run.stopped) jobFinished(params, later ||").substringBefore("}")
        assertTrue("The job looks once more before it ends", "turn in TranscriptStore.files(this).turns()" in end)
        assertTrue("Without the model there is nothing to come back for", "TranscriptModelStore.ready(this) &&" in end)
    }

    // --- Everything at once ---

    @Test fun nothingMixesOrComesBackWhateverHappensInBetween() {
        repeat(40) { round ->
            val random = Random(round)
            val names = (0 until 4).map { "$round-$it.ogg" }
            names.forEach { record(it); ask(it, TranscriptTurn.entries.random(random)) }
            val deleted = mutableSetOf<String>()
            meanwhile = { if (it % 2 == 0) Thread.yield() }
            var over = false
            val speakers = TranscriptTurn.entries.map { turn -> thread { while (!over) { writer().work(turn) { over }; Thread.yield() } } }
            repeat(60) {
                val name = names.random(random)
                when (random.nextInt(8)) {
                    0 -> if (File(library, name).isFile) { moveToTrash(name); if (random.nextBoolean()) { deleteForever(name); deleted += name } }
                    1, 2 -> if (File(trash, name).isFile) restore(name)
                    3 -> files.changeLanguage(listOf("en", "fr", "hi").random(random))
                    4 -> ask(name, TranscriptTurn.entries.random(random), listOf("en", "fr").random(random))
                    5 -> files.askIfMissing(name) { request(name, TranscriptTurn.OLDER) }
                    6 -> files.prune()
                    else -> Thread.sleep(1)
                }
            }
            names.filter { File(trash, it).isFile }.forEach(::restore)
            over = true
            speakers.forEach { it.join(20_000); assertFalse(it.isAlive) }
            TranscriptTurn.entries.forEach { assertFalse(run(it)) }
            deleted.forEach { name -> assertTrue("$name came back: ${left()}", left().none { it.startsWith(name) }) }
            (names - deleted).forEach { name -> transcript(name)?.let { assertWhole(name, it.language) } ?: assertNull(files.request(name)) }
            names.forEach { File(library, it).delete() }
            files.prune()
            assertEquals(emptyList<String>(), left())
        }
    }

    /** VREC's two processes are two Java machines here, with nothing in common but the files. */
    @Test fun aSecondProcessCannotBringItBackEither() {
        val java = File(System.getProperty("java.home"), "bin/java").path
        repeat(3) { round ->
            record(); assertTrue(ask())
            val process = ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), OtherProcess::class.java.name,
                root.path, library.path, trash.path).redirectErrorStream(true).start()
            val output = StringBuilder()
            val reader = thread { process.inputStream.bufferedReader().forEachLine { synchronized(output) { output.appendLine(it) } } }
            fun said(word: String) = synchronized(output) { word in output }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
            while (!said("SAVED") && process.isAlive && System.nanoTime() < deadline) Thread.sleep(2)
            assertTrue(output.toString(), said("SAVED"))
            Thread.sleep(round * 7L)
            moveToTrash(); deleteForever()
            val atOnce = left()
            assertTrue(process.waitFor(60, TimeUnit.SECONDS)); reader.join()
            assertTrue(output.toString(), said("OUTDATED"))
            assertEquals(emptyList<String>(), atOnce)
            assertEquals(emptyList<String>(), left())
        }
    }

    object OtherProcess {
        @JvmStatic fun main(args: Array<String>) {
            val files = TranscriptFiles(File(args[0]), File(args[1]), File(args[2]))
            val mine = files.claim(files.next(TranscriptTurn.NOW)!!)!!
            var text = Transcript(500, mine.modelId, mine.language, emptyList(), 0, 1_000_000, complete = false)
            for (i in 0L until 200_000L) {
                text = text.copy(lines = (text.lines + TranscriptLine(i, i + 1, "word$i")).takeLast(200), nextMs = i)
                val saved = files.save(mine, text)
                if (i == 5L) println("SAVED")
                if (saved != Saved.YES) { println(saved); return }
            }
        }
    }

    private companion object {
        const val CALL = "20260101_090000_IN.ogg"
        const val STRETCHES = 6
    }
}
