package com.vrec.app.transcript

import android.app.ActivityManager
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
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
        refresh(context)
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
            TranscriptQueue.names(context).mapNotNull { TranscriptQueue.get(context, it) }
                .filter { it.turn != TranscriptTurn.NOW }.forEach { TranscriptQueue.remove(context, it.audioName) }
            listOf(TranscriptTurn.NEW, TranscriptTurn.OLDER).forEach { jobs(context).cancel(it.jobId) }
        }
    }

    fun setMobileData(context: Context, on: Boolean) {
        Prefs.of(context).edit().putBoolean(MOBILE_DATA, on).apply()
        if (isOn(context) && needsDownload(context)) TranscriptModelWorker.start(context, replace = true)
    }

    internal fun setLanguage(context: Context, language: SpokenLanguage) {
        Prefs.of(context).edit().putString(LANGUAGE, language.code).apply()
        // Work already waiting follows the new choice too.
        TranscriptQueue.names(context).mapNotNull { TranscriptQueue.get(context, it) }
            .forEach { TranscriptQueue.put(context, it.copy(language = language.code, modelId = modelFor(context).id)) }
        // Another language can need another model.
        refresh(context)
    }

    /** Frees the space again. Transcripts already made are kept. */
    fun removeModel(context: Context) {
        turnOff(context)
        TranscriptModelStore.delete(context)
    }

    internal fun modelFor(context: Context): TranscriptModel =
        if (language(context) == SpokenLanguage.KREOL) TranscriptModel.KREOL else TranscriptModel.forMemory(memory(context))

    internal fun kreolFits(context: Context): Boolean = TranscriptModel.kreolFits(memory(context), Process.is64Bit())

    private fun memory(context: Context): Long =
        ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem

    private fun needsDownload(context: Context) = TranscriptModelStore.missingBytes(context, modelFor(context)) > 0L

    /** Called once a finished recording and its details are safely saved. */
    fun onRecordingSaved(context: Context, audio: File) {
        if (!isOn(context) || !automatic(context)) return
        ask(context, audio, TranscriptTurn.NEW)
    }

    /** Someone tapped "Write transcript", or wants it written again. */
    fun request(context: Context, audio: File) {
        TranscriptStore.delete(context, audio.name)
        ask(context, audio, TranscriptTurn.NOW)
    }

    /** Fill in what is missing and pick up work a restart left behind. Safe to call often. */
    fun refresh(context: Context) {
        if (!isOn(context)) return
        // Quit also ends a download; opening VREC again picks it up where it stopped.
        if (needsDownload(context)) { TranscriptModelWorker.start(context); return }
        // The Kreol model still has to be imported.
        if (!TranscriptModelStore.ready(context)) return
        if (automatic(context)) {
            val waiting = TranscriptQueue.names(context).toSet()
            RecordingStore.list(context).map { it.file }
                .filter { it.name !in waiting && TranscriptStore.read(context, it)?.complete != true }
                .forEach { put(context, it, TranscriptTurn.OLDER) }
        }
        schedule(context)
    }

    private fun ask(context: Context, audio: File, turn: TranscriptTurn) {
        put(context, audio, turn)
        schedule(context)
    }

    private fun put(context: Context, audio: File, turn: TranscriptTurn) {
        TranscriptQueue.put(context, TranscriptRequest(audio.name, turn, modelFor(context).id, language(context).code))
    }

    /** One job per kind of work, so waiting for a charger never holds up what somebody asked for. */
    internal fun schedule(context: Context) {
        if (!isOn(context) || !TranscriptModelStore.ready(context)) return
        val jobs = jobs(context)
        TranscriptQueue.turns(context).forEach { turn ->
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
        KreolImport.cancel(context)
        TranscriptModelWorker.cancel(context)
        TranscriptTurn.entries.forEach { jobs(context).cancel(it.jobId) }
    }

    private fun stopWork(context: Context) {
        TranscriptTurn.entries.forEach { jobs(context).cancel(it.jobId) }
        TranscriptQueue.names(context).forEach { TranscriptQueue.remove(context, it) }
    }

    private fun jobs(context: Context) = context.getSystemService(JobScheduler::class.java)

    internal fun announce(context: Context) =
        context.sendBroadcast(Intent(ACTION_CHANGED).setPackage(context.packageName))
}
