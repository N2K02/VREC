package com.vrec.app.transcript

import android.app.job.JobParameters
import android.app.job.JobService
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import com.vrec.app.Log
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Writes transcripts in a process of its own. The speech model needs a few hundred megabytes, and
 * Android must never have to choose between that and the part of VREC that records calls.
 */
class TranscriptService : JobService() {
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "transcripts") }
    private val stopped = ConcurrentHashMap.newKeySet<Int>()

    override fun onStartJob(params: JobParameters): Boolean {
        val turn = TranscriptTurn.entries.firstOrNull { it.jobId == params.jobId } ?: return false
        stopped.remove(params.jobId)
        worker.execute {
            val later = runCatching { TranscriptWriter(this).work(turn) { params.jobId in stopped } }
                .onFailure { Log.w("Transcript work stopped", it) }.getOrDefault(true)
            if (params.jobId !in stopped) jobFinished(params, later)
        }
        return true
    }

    /** Whatever is finished so far is saved; the job comes back and goes on from there. */
    override fun onStopJob(params: JobParameters): Boolean {
        stopped += params.jobId
        return true
    }

    override fun onDestroy() {
        TranscriptTurn.entries.forEach { stopped += it.jobId }
        worker.shutdown()
        super.onDestroy()
    }
}

/** Whether this is a good moment, so transcripts never cost a call, a hot phone or a flat battery. */
internal object TranscriptTiming {
    fun goodMoment(audioMode: Int, thermal: Int, asked: Boolean): Boolean =
        audioMode == AudioManager.MODE_NORMAL &&
            thermal < (if (asked) PowerManager.THERMAL_STATUS_SEVERE else PowerManager.THERMAL_STATUS_MODERATE)

    /** A quarter of the cores in the background, most of them when somebody waits. More than four doesn't help. */
    fun threads(cores: Int, asked: Boolean): Int = (if (asked) cores - 2 else cores / 4).coerceIn(1, 4)
}

internal class TranscriptWriter(private val context: Context) {
    private var engine: SpeechEngine? = null

    /** Works through everything waiting for this [turn]. True when some of it has to wait for later. */
    fun work(turn: TranscriptTurn, stop: () -> Boolean): Boolean {
        val asked = turn == TranscriptTurn.NOW
        // Background priority keeps this on the small, frugal cores and away from what's on screen.
        Process.setThreadPriority(if (asked) Process.THREAD_PRIORITY_DEFAULT else Process.THREAD_PRIORITY_BACKGROUND)
        val pause = { stop() || !goodMoment(asked) }
        // The download hands its waiting work back once it is complete.
        if (!TranscriptModelStore.ready(context)) return false
        try {
            while (true) {
                val request = TranscriptQueue.next(context, turn) ?: return false
                if (pause()) return true
                val audio = TranscriptQueue.audio(context, request)
                if (audio == null) { TranscriptQueue.remove(context, request.audioName); continue }
                if (request.hopeless) {
                    fail(audio, request, "This recording couldn't be transcribed.")
                    continue
                }
                TranscriptQueue.put(context, request.copy(tries = request.tries + 1))
                val done = try {
                    write(audio, request, pause)
                } catch (error: Exception) {
                    Log.w("A recording could not be transcribed", error)
                    if (request.tries + 1 >= TranscriptRequest.MAX_TRIES) fail(audio, request, "This recording couldn't be transcribed.")
                    continue
                }
                if (!done) {
                    // Interrupted, not broken.
                    TranscriptQueue.get(context, request.audioName)?.let { TranscriptQueue.put(context, it.copy(tries = 0)) }
                    return true
                }
                TranscriptQueue.remove(context, request.audioName)
                Transcripts.announce(context)
            }
        } finally {
            engine?.close()
            engine = null
        }
    }

    private fun goodMoment(asked: Boolean): Boolean {
        val thermal = if (Build.VERSION.SDK_INT >= 29) context.getSystemService(PowerManager::class.java).currentThermalStatus else 0
        return TranscriptTiming.goodMoment(context.getSystemService(AudioManager::class.java).mode, thermal, asked)
    }

    private fun fail(audio: File, request: TranscriptRequest, reason: String) {
        val before = TranscriptStore.read(context, audio)
        TranscriptStore.write(context, audio, Transcript(audio.length(), request.modelId, request.language,
            before?.lines.orEmpty(), before?.nextMs ?: 0L, before?.durationMs ?: 0L, complete = true, failure = reason))
        TranscriptQueue.remove(context, request.audioName)
        Transcripts.announce(context)
    }

    /** True when the whole recording is written down, false when it had to stop on the way. */
    fun write(audio: File, request: TranscriptRequest, pause: () -> Boolean): Boolean {
        val model = TranscriptModel.byId(request.modelId) ?: Transcripts.modelFor(context)
        check(TranscriptModelStore.ready(context, model)) { "Speech model missing" }
        val threads = TranscriptTiming.threads(Runtime.getRuntime().availableProcessors(), request.turn == TranscriptTurn.NOW)
        val speech = engine?.takeIf { it.model == model && it.language == request.language && it.threads == threads }
            ?: run {
                engine?.close()
                engine = null
                SpeechEngine(TranscriptModelStore.dir(context, model), model, request.language, threads).also { engine = it }
            }
        speech.reset()
        val source = RecordingAudio(audio)
        val began = SystemClock.elapsedRealtime()
        val earlier = TranscriptStore.read(context, audio)?.takeIf { !it.complete && it.modelId == model.id }
        var state = earlier ?: Transcript(audio.length(), model.id, request.language, emptyList(), 0L, source.durationMs(), complete = false)
        val earlierWork = state.workMs
        var firstMs = 0L
        var heardSamples = 0L

        fun save(nextMs: Long, line: TranscriptLine? = null, complete: Boolean = false) {
            state = state.copy(lines = if (line == null) state.lines else state.lines + line, nextMs = maxOf(nextMs, state.nextMs),
                complete = complete, workMs = earlierWork + SystemClock.elapsedRealtime() - began)
            check(TranscriptStore.write(context, audio, state)) { "Transcript could not be saved" }
            // Real progress: earlier trouble no longer counts.
            TranscriptQueue.get(context, request.audioName)?.takeIf { it.tries > 0 }
                ?.let { TranscriptQueue.put(context, it.copy(tries = 0)) }
        }

        fun writeDown(): Boolean {
            while (true) {
                val heard = speech.next() ?: return true
                val start = firstMs + heard.startSample * 1000 / SpeechSamples.RATE
                val end = firstMs + heard.endSample * 1000 / SpeechSamples.RATE
                val text = TranscriptText.clean(heard.text)
                save(end, if (text.isEmpty()) null else TranscriptLine(start, end, text))
                Transcripts.announce(context)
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
        val seconds = state.workMs / 1000.0
        Log.i("Transcript finished: ${state.durationMs / 1000} s of audio in ${"%.1f".format(java.util.Locale.ROOT, seconds)} s, " +
            "${state.lines.size} lines, model ${model.id}, $threads threads")
        return true
    }
}
