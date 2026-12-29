package com.vrec.app.transcript

import android.app.ActivityManager
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import com.vrec.app.Log
import com.vrec.app.Prefs
import com.vrec.app.recording.RecordingStore
import java.io.File

/** The rest of the app's way in: settings, asking for a transcript, and what is waiting. */
object Transcripts {
    private const val ON = "transcripts_on"
    private const val AUTOMATIC = "transcripts_automatic"
    private const val LANGUAGE = "transcripts_language"
    private const val MOBILE_DATA = "transcripts_mobile_data"
    private const val OFFER_CLOSED = "transcripts_offer_closed"

    /** Sent inside VREC only, when the speech process has written something. */
    const val ACTION_CHANGED = "com.vrec.app.transcript.CHANGED"

    fun isOn(context: Context): Boolean = Prefs.of(context).getBoolean(ON, false)
    fun automatic(context: Context): Boolean = Prefs.of(context).getBoolean(AUTOMATIC, true)
    fun mobileData(context: Context): Boolean = Prefs.of(context).getBoolean(MOBILE_DATA, false)
    internal fun language(context: Context): SpokenLanguage = SpokenLanguage.byCode(Prefs.of(context).getString(LANGUAGE, ""))
    fun offerClosed(context: Context): Boolean = Prefs.of(context).getBoolean(OFFER_CLOSED, false)
    fun closeOffer(context: Context) = Prefs.of(context).edit().putBoolean(OFFER_CLOSED, true).apply()

    /** The person's own choice starts the one download; everything after it works without internet. */
    fun turnOn(context: Context) {
        Prefs.of(context).edit().putBoolean(ON, true).putBoolean(OFFER_CLOSED, true).apply()
        if (TranscriptModelStore.ready(context)) refresh(context) else TranscriptModelWorker.start(context)
    }

    /** Stops the work and the download. Finished transcripts stay with their recordings. */
    fun turnOff(context: Context) {
        Prefs.of(context).edit().putBoolean(ON, false).apply()
        TranscriptModelWorker.cancel(context)
        stopWork(context)
    }

    fun setAutomatic(context: Context, on: Boolean) {
        Prefs.of(context).edit().putBoolean(AUTOMATIC, on).apply()
        if (on) refresh(context) else {
            files(context).drop { it.turn != TranscriptTurn.NOW }
            listOf(TranscriptTurn.NEW, TranscriptTurn.OLDER).forEach { jobs(context).cancel(it.jobId) }
        }
    }

    fun setMobileData(context: Context, on: Boolean) {
        Prefs.of(context).edit().putBoolean(MOBILE_DATA, on).apply()
        if (isOn(context) && !TranscriptModelStore.ready(context)) TranscriptModelWorker.start(context, replace = true)
    }

    internal fun setLanguage(context: Context, language: SpokenLanguage) {
        Prefs.of(context).edit().putString(LANGUAGE, language.code).apply()
        // Waiting and running work follows the new choice too. Finished transcripts stay as they are.
        files(context).changeLanguage(language.code)
        announce(context)
        schedule(context)
    }

    /** Frees the space again. Transcripts already made are kept. */
    fun removeModel(context: Context) {
        turnOff(context)
        TranscriptModelStore.delete(context)
    }

    internal fun modelFor(context: Context): TranscriptModel {
        val memory = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        return TranscriptModel.forMemory(memory.totalMem)
    }

    /** Called once a finished recording and its details are safely saved. */
    fun onRecordingSaved(context: Context, audio: File) {
        if (!isOn(context) || !automatic(context)) return
        fill(context, audio, TranscriptTurn.NEW)
        schedule(context)
    }

    /** Someone tapped "Write transcript", or wants it written again. */
    fun request(context: Context, audio: File) {
        files(context).askAgain(audio.name) { newRequest(context, audio, TranscriptTurn.NOW) }
        schedule(context)
    }

    /** Fill in what is missing and pick up work a restart left behind. Safe to call often. */
    fun refresh(context: Context) {
        if (!isOn(context)) return
        // Quit also ends a download; opening VREC again picks it up where it stopped.
        if (!TranscriptModelStore.ready(context)) { TranscriptModelWorker.start(context); return }
        if (automatic(context)) {
            val waiting = files(context).requests().mapTo(HashSet()) { it.audioName }
            RecordingStore.list(context).map { it.file }
                .filter { it.name !in waiting && TranscriptStore.read(context, it)?.complete != true }
                .forEach { fill(context, it, TranscriptTurn.OLDER) }
        }
        schedule(context)
    }

    /** A recording came back from the trash, and its unfinished transcript with it. */
    fun onRecordingRestored(context: Context) = refresh(context)

    private fun fill(context: Context, audio: File, turn: TranscriptTurn) {
        files(context).askIfMissing(audio.name) {
            // Looked at again here, because somebody may just have switched it off.
            if (isOn(context) && automatic(context)) newRequest(context, audio, turn) else null
        }
    }

    private fun newRequest(context: Context, audio: File, turn: TranscriptTurn) =
        TranscriptRequest(audio.name, turn, modelFor(context).id, language(context).code)

    private fun files(context: Context) = TranscriptStore.files(context)

    /** One job per kind of work, so waiting for a charger never holds up what somebody asked for. */
    internal fun schedule(context: Context) {
        if (!isOn(context) || !TranscriptModelStore.ready(context)) return
        val jobs = jobs(context)
        files(context).turns().forEach { turn ->
            // Scheduling a job that is already running would stop it.
            if (jobs.getPendingJob(turn.jobId) != null) return@forEach
            val scheduled = turn == TranscriptTurn.NOW && Build.VERSION.SDK_INT >= 31 &&
                runCatching { jobs.schedule(job(context, turn, expedited = true)) }.getOrNull() == JobScheduler.RESULT_SUCCESS
            if (!scheduled) runCatching { jobs.schedule(job(context, turn, expedited = false)) }
                .onFailure { Log.w("Transcript work could not be scheduled", it) }
        }
    }

    private fun job(context: Context, turn: TranscriptTurn, expedited: Boolean): JobInfo =
        JobInfo.Builder(turn.jobId, ComponentName(context, TranscriptService::class.java)).apply {
            setBackoffCriteria(60_000L, JobInfo.BACKOFF_POLICY_LINEAR)
            if (expedited && Build.VERSION.SDK_INT >= 31) setExpedited(true)
            else {
                setPersisted(true)
                if (turn != TranscriptTurn.NOW) setRequiresBatteryNotLow(true)
                if (turn == TranscriptTurn.OLDER) setRequiresCharging(true)
                // A plain job needs at least one condition; "right away" is one.
                if (turn == TranscriptTurn.NOW) setOverrideDeadline(0L)
            }
        }.build()

    /** Quit: nothing runs any more. What is waiting stays saved and goes on once VREC is opened. */
    fun rest(context: Context) {
        TranscriptModelWorker.cancel(context)
        TranscriptTurn.entries.forEach { jobs(context).cancel(it.jobId) }
    }

    private fun stopWork(context: Context) {
        TranscriptTurn.entries.forEach { jobs(context).cancel(it.jobId) }
        files(context).drop { true }
    }

    private fun jobs(context: Context) = context.getSystemService(JobScheduler::class.java)

    internal fun announce(context: Context) =
        context.sendBroadcast(Intent(ACTION_CHANGED).setPackage(context.packageName))
}
