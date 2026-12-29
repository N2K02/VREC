package com.vrec.app.transcript

import com.vrec.app.Log
import java.io.File
import java.io.IOException
import java.util.Locale

/** Writes down what was said. Saves only through [files], which refuses work that is out of date. */
internal class TranscriptWriter(
    private val files: TranscriptFiles,
    private val ready: (TranscriptModel) -> Boolean,
    private val usualModel: () -> TranscriptModel,
    private val goodMoment: (asked: Boolean) -> Boolean,
    private val openSound: (File) -> CallSound,
    private val openSpeech: (TranscriptModel, language: String, threads: Int) -> Speech,
    private val announce: () -> Unit,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val note: (String, Throwable?) -> Unit = { text, error -> if (error == null) Log.i(text) else Log.w(text, error) },
) {
    private enum class Outcome { WRITTEN, INTERRUPTED, OUTDATED }

    /** Deleted, moved to the trash, or asked for again in another way: stop here and look at what is waiting. */
    private class Outdated : Exception(null, null, false, false)

    private data class Voice(val model: TranscriptModel, val language: String, val threads: Int)

    private var speech: Pair<Voice, Speech>? = null

    /** Works through everything waiting for this [turn]. True when some of it has to wait for later. */
    fun work(turn: TranscriptTurn, stop: () -> Boolean): Boolean {
        val asked = turn == TranscriptTurn.NOW
        val pause = { stop() || !goodMoment(asked) }
        // The download hands its waiting work back once it is complete.
        if (!ready(usualModel())) return false
        try {
            while (true) {
                val waiting = files.next(turn) ?: return false
                if (pause()) return true
                if (waiting.hopeless) { fail(waiting); continue }
                val mine = files.claim(waiting) ?: continue
                try {
                    when (write(mine, pause)) {
                        Outcome.WRITTEN -> announce()
                        Outcome.OUTDATED -> note("Transcript work was out of date and left alone", null)
                        Outcome.INTERRUPTED -> { files.interrupted(mine); return true }
                    }
                } catch (error: Exception) {
                    // Its next tries are counted in the request.
                    note("A recording could not be transcribed", error)
                }
            }
        } finally {
            close()
        }
    }

    private fun close() {
        speech?.second?.close()
        speech = null
    }

    private fun fail(waiting: TranscriptRequest) {
        val bytes = files.audio(waiting.audioName).length()
        val before = files.transcript(waiting.audioName, bytes)?.takeIf { it.goesWith(waiting) }
        val failed = Transcript(bytes, waiting.modelId, waiting.language, before?.lines.orEmpty(), before?.nextMs ?: 0L,
            before?.durationMs ?: 0L, complete = true, failure = "This recording couldn't be transcribed.")
        if (files.save(waiting, failed) == Saved.FAILED) files.giveUp(waiting)
        announce()
    }

    /** Only the same model in the same language may go on with an unfinished transcript. */
    private fun Transcript.goesWith(request: TranscriptRequest) =
        !complete && modelId == request.modelId && language == request.language

    private fun write(request: TranscriptRequest, pause: () -> Boolean): Outcome = try {
        if (writeAll(request, pause)) Outcome.WRITTEN else Outcome.INTERRUPTED
    } catch (_: Outdated) {
        Outcome.OUTDATED
    }

    /** True when the whole recording is written down, false when it had to stop on the way. */
    private fun writeAll(asked: TranscriptRequest, pause: () -> Boolean): Boolean {
        val audio = files.audio(asked.audioName)
        val model = TranscriptModel.byId(asked.modelId) ?: usualModel()
        val request = asked.copy(modelId = model.id)
        check(ready(model)) { "Speech model missing" }
        val voice = Voice(model, request.language,
            TranscriptTiming.threads(Runtime.getRuntime().availableProcessors(), request.turn == TranscriptTurn.NOW))
        val speech = speech?.takeIf { it.first == voice }?.second ?: run {
            close()
            openSpeech(model, voice.language, voice.threads).also { speech = voice to it }
        }
        speech.reset()
        val source = openSound(audio)
        val began = clockMs()
        val bytes = audio.length()
        var state = files.transcript(request.audioName, bytes)?.takeIf { it.goesWith(request) }
            ?: Transcript(bytes, model.id, request.language, emptyList(), 0L, source.durationMs(), complete = false)
        val earlierWork = state.workMs
        var firstMs = 0L
        var heardSamples = 0L

        fun save(nextMs: Long, line: TranscriptLine? = null, complete: Boolean = false) {
            state = state.copy(lines = if (line == null) state.lines else state.lines + line, nextMs = maxOf(nextMs, state.nextMs),
                complete = complete, workMs = earlierWork + clockMs() - began)
            when (files.save(request, state)) {
                Saved.YES -> Unit
                Saved.OUTDATED -> throw Outdated()
                Saved.FAILED -> throw IOException("Transcript could not be saved")
            }
        }

        fun writeDown(): Boolean {
            while (true) {
                val heard = speech.next() ?: return true
                val start = firstMs + heard.startSample * 1000 / SpeechSamples.RATE
                val end = firstMs + heard.endSample * 1000 / SpeechSamples.RATE
                val text = TranscriptText.clean(heard.text)
                save(end, if (text.isEmpty()) null else TranscriptLine(start, end, text))
                announce()
                if (pause()) return false
            }
        }

        val reachedEnd = source.read(state.nextMs) { first, samples ->
            firstMs = first
            speech.listen(samples)
            heardSamples += samples.size
            val now = firstMs + heardSamples * 1000 / SpeechSamples.RATE
            // Remember long silences too, so a stopped job doesn't listen to them twice.
            if (!speech.speaking && now - state.nextMs > 60_000L && speech.nothingWaiting) {
                save(now - 1_000L)
                if (pause()) return@read false
            }
            writeDown()
        }
        if (!reachedEnd) return false
        speech.finish()
        if (!writeDown()) return false
        save(state.durationMs, complete = true)
        note("Transcript finished: ${state.durationMs / 1000} s of audio in ${"%.1f".format(Locale.ROOT, state.workMs / 1000.0)} s, " +
            "${state.lines.size} lines, model ${model.id}, ${voice.threads} threads", null)
        return true
    }
}
