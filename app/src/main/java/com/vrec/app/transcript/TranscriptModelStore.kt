package com.vrec.app.transcript

import android.content.Context
import android.os.StatFs
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.vrec.app.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/** The speech model on this phone. A file only gets its real name after its checksum was right. */
internal object TranscriptModelStore {
    private fun root(context: Context) = File(context.filesDir, "speech-model")
    fun dir(context: Context, model: TranscriptModel) = File(root(context), model.id)

    fun ready(context: Context, model: TranscriptModel = Transcripts.modelFor(context)): Boolean =
        missingBytes(context, model) == 0L && (model != TranscriptModel.KREOL || missingKreol(context).none { it != KreolPart.WORDS })

    /** Which files the person still has to import. An imported file was checked before it got its name. */
    fun missingKreol(context: Context): Set<KreolPart> =
        KreolPart.entries.filterNotTo(mutableSetOf()) { File(dir(context, TranscriptModel.KREOL), it.fileName).isFile }

    /** Frees the downloaded models. The Kreol one can't be downloaded again, so it has its own button. */
    fun delete(context: Context) = TranscriptModel.entries.filter { it != TranscriptModel.KREOL }
        .forEach { dir(context, it).deleteRecursively() }

    fun deleteKreol(context: Context) { dir(context, TranscriptModel.KREOL).deleteRecursively() }

    fun missingBytes(context: Context, model: TranscriptModel): Long =
        model.files.filterNot { File(dir(context, model), it.name).length() == it.bytes }.sumOf { it.bytes }
}

/** What the Settings page says about the download. */
internal sealed interface ModelState {
    data object Missing : ModelState
    data object Waiting : ModelState
    data class Downloading(val part: Float) : ModelState
    data class Failed(val reason: String) : ModelState
    data object Ready : ModelState

    companion object {
        fun of(ready: Boolean, state: WorkInfo.State?, part: Float, reason: String?): ModelState = when {
            ready -> Ready
            state == WorkInfo.State.RUNNING -> Downloading(part.coerceIn(0f, 1f))
            state == WorkInfo.State.ENQUEUED || state == WorkInfo.State.BLOCKED -> Waiting
            state == WorkInfo.State.FAILED -> Failed(reason ?: "The download didn't finish.")
            else -> Missing
        }
    }
}

/**
 * The only thing transcripts ever use the internet for: fetching the speech model once. Nothing
 * about the person, the phone or a call is sent. Goes on where it stopped.
 */
class TranscriptModelWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val context = applicationContext
        val model = Transcripts.modelFor(context)
        val folder = TranscriptModelStore.dir(context, model).apply { mkdirs() }
        if (StatFs(folder.path).availableBytes < TranscriptModelStore.missingBytes(context, model) + SPARE_BYTES)
            return@withContext Result.failure(workDataOf(REASON to "Not enough free space on this phone."))
        try {
            var before = 0L
            for (file in model.files) {
                val target = File(folder, file.name)
                if (target.length() != file.bytes) fetch(file, target) { got ->
                    setProgress(workDataOf(PART to ((before + got).toFloat() / model.totalBytes)))
                }
                before += file.bytes
            }
            Log.i("Speech model ready: " + model.id)
            Transcripts.refresh(context)
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (wrong: WrongFile) {
            Log.w("Speech model file failed its checksum: " + wrong.message)
            if (runAttemptCount >= 2) Result.failure(workDataOf(REASON to "The downloaded file was damaged. Try again later."))
            else Result.retry()
        } catch (error: IOException) {
            Log.w("Speech model download interrupted", error)
            if (runAttemptCount >= 20) Result.failure(workDataOf(REASON to "The download kept stopping. Check the connection."))
            else Result.retry()
        }
    }

    private suspend fun fetch(file: ModelFile, target: File, progress: suspend (Long) -> Unit) {
        val part = File(target.path + ".part")
        if (part.length() > file.bytes) part.delete()
        if (part.length() < file.bytes) {
            val connection = URL(file.url).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 20_000
                connection.readTimeout = 30_000
                if (part.length() > 0L) connection.setRequestProperty("Range", "bytes=${part.length()}-")
                val code = connection.responseCode
                if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) throw IOException("HTTP $code")
                val resumed = code == HttpURLConnection.HTTP_PARTIAL
                var got = if (resumed) part.length() else 0L
                var told = 0L
                connection.inputStream.use { input ->
                    FileOutputStream(part, resumed).use { output ->
                        val buffer = ByteArray(128 * 1024)
                        while (true) {
                            if (isStopped) throw CancellationException("Download stopped")
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            got += read
                            if (got > file.bytes) throw WrongFile(file.name, part)
                            if (got - told > 1_500_000L) { told = got; progress(got) }
                        }
                        output.fd.sync()
                    }
                }
                if (got < file.bytes) throw IOException("Connection closed early")
            } finally {
                connection.disconnect()
            }
        }
        if (!file.matches(part)) throw WrongFile(file.name, part)
        if (!part.renameTo(target)) throw IOException("Could not keep ${file.name}")
        progress(file.bytes)
    }

    private class WrongFile(name: String, part: File) : Exception(name) { init { part.delete() } }

    companion object {
        private const val NAME = "vrec-speech-model"
        private const val PART = "part"
        private const val REASON = "reason"
        private const val SPARE_BYTES = 200_000_000L

        fun start(context: Context, replace: Boolean = false) {
            val network = if (Transcripts.mobileData(context)) NetworkType.CONNECTED else NetworkType.UNMETERED
            WorkManager.getInstance(context).enqueueUniqueWork(NAME,
                if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<TranscriptModelWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
                    .build())
        }

        fun cancel(context: Context) { WorkManager.getInstance(context).cancelUniqueWork(NAME) }

        internal fun states(context: Context): Flow<ModelState> =
            WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(NAME).map { list ->
                val info = list.firstOrNull()
                ModelState.of(TranscriptModelStore.ready(context), info?.state,
                    info?.progress?.getFloat(PART, 0f) ?: 0f, info?.outputData?.getString(REASON))
            }
    }
}
