package com.vrec.app.transcript

import android.app.job.JobParameters
import android.app.job.JobService
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import com.vrec.app.Log
import java.util.concurrent.Executors

/**
 * Writes transcripts in a process of its own. The speech model needs a few hundred megabytes, and
 * Android must never have to choose between that and the part of VREC that records calls.
 */
class TranscriptService : JobService() {
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "transcripts") }
    private val runs = JobRuns()

    override fun onStartJob(params: JobParameters): Boolean {
        val turn = TranscriptTurn.entries.firstOrNull { it.jobId == params.jobId } ?: return false
        val run = runs.start(params.jobId)
        worker.execute {
            // Background priority keeps this on the small, frugal cores and away from what's on screen.
            Process.setThreadPriority(if (turn == TranscriptTurn.NOW) Process.THREAD_PRIORITY_DEFAULT else Process.THREAD_PRIORITY_BACKGROUND)
            val later = !run.stopped && runCatching { transcriptWriter(this).work(turn) { run.stopped } }
                .onFailure { Log.w("Transcript work stopped", it) }.getOrDefault(true)
            // Something may have been asked for while the last recording was being finished.
            if (!run.stopped) jobFinished(params, later ||
                TranscriptModelStore.ready(this) && turn in TranscriptStore.files(this).turns())
        }
        return true
    }

    /** Whatever is finished so far is saved; the job comes back and goes on from there. */
    override fun onStopJob(params: JobParameters): Boolean {
        runs.stop(params.jobId)
        return true
    }

    override fun onDestroy() {
        runs.stopAll()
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

private fun transcriptWriter(context: Context) = TranscriptWriter(
    files = TranscriptStore.files(context),
    ready = { model -> TranscriptModelStore.ready(context, model) },
    usualModel = { Transcripts.modelFor(context) },
    goodMoment = { asked ->
        val thermal = if (Build.VERSION.SDK_INT >= 29) context.getSystemService(PowerManager::class.java).currentThermalStatus else 0
        TranscriptTiming.goodMoment(context.getSystemService(AudioManager::class.java).mode, thermal, asked)
    },
    openSound = ::RecordingAudio,
    openSpeech = { model, language, threads -> SpeechEngine(TranscriptModelStore.dir(context, model), model, language, threads) },
    announce = { Transcripts.announce(context) },
)
