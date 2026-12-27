package com.vrec.app.transcript

import android.content.Context
import android.os.StatFs
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.vrec.app.Log
import com.vrec.app.Prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/** The person's own Google Drive folder with the Kreol model. The link is only kept on this phone. */
internal object KreolLink {
    private const val LINK = "transcripts_kreol_folder"
    private const val VERSION = "transcripts_kreol_version_"
    /** Editable default — change this if you move the model to a different folder. */
    internal const val DEFAULT_FOLDER = "15SexISClW-PZeNVinkcRKmSOZZrtUO4s"

    fun folder(context: Context): String? = Prefs.of(context).getString(LINK, null) ?: DEFAULT_FOLDER
    fun remember(context: Context, folder: String) = Prefs.of(context).edit().putString(LINK, folder).apply()

    fun version(context: Context, part: KreolPart): String? = Prefs.of(context).getString(VERSION + part.name, null)
    /** Null when a file came from somewhere else, so the next download replaces it. */
    fun setVersion(context: Context, part: KreolPart, version: String?) =
        Prefs.of(context).edit().apply { if (version == null) remove(VERSION + part.name) else putString(VERSION + part.name, version) }.apply()

    /** The folder's id out of what somebody pasted. Only Google Drive folders are accepted. */
    fun parse(pasted: String): String? =
        Regex("^https://drive\\.google\\.com/(?:drive/(?:u/\\d+/)?(?:mobile/)?folders/|embeddedfolderview\\?id=)([\\w-]{20,80})(?:[/?#&].*)?$")
            .find(pasted.trim())?.groupValues?.get(1)

    /** Which of the folder's files are the Kreol model's, from Drive's plain list of it. */
    fun files(page: String): Map<KreolPart, String> {
        val entry = Regex("id=\"entry-([\\w-]{20,80})\".*?class=\"flip-entry-title\">([^<]*)<", RegexOption.DOT_MATCHES_ALL)
        val found = entry.findAll(page).map { it.groupValues[2].trim() to it.groupValues[1] }.toList()
        return KreolPart.entries.mapNotNull { part -> found.firstOrNull { it.first == part.fileName }?.let { part to it.second } }.toMap()
    }

    fun listAddress(folder: String) = "https://drive.google.com/embeddedfolderview?id=$folder"
    fun fileAddress(id: String) = "https://drive.usercontent.google.com/download?id=$id&export=download&confirm=t"
}

/** Fetches the Kreol model from that folder. It only reads, and goes on where it stopped. */
class KreolLinkWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private class Unusable(message: String) : Exception(message)
    private class Source(val part: KreolPart, val id: String, val bytes: Long, val version: String)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val context = applicationContext
        val folder = KreolLink.folder(context) ?: return@withContext Result.failure()
        try {
            KreolImport.report(ImportState.Copying(0f))
            val changed = download(context, folder)
            Log.i("Kreol model downloaded: $changed new files")
            KreolImport.report(ImportState.Done(if (changed == 0) "You already have the newest files."
                else KreolImport.message(KreolPart.entries.toSet(), TranscriptModelStore.missingKreol(context))))
            Transcripts.refresh(context)
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (unusable: Unusable) {
            Log.w("Kreol folder can't be used: " + unusable.message)
            KreolImport.report(ImportState.Failed(unusable.message!!))
            Result.failure()
        } catch (error: IOException) {
            Log.w("Kreol download interrupted", error)
            if (runAttemptCount >= 20) {
                KreolImport.report(ImportState.Failed("The download kept stopping. Check the connection."))
                Result.failure()
            } else {
                KreolImport.report(ImportState.Waiting)
                Result.retry()
            }
        }
    }

    private fun download(context: Context, folder: String): Int {
        val page = open(KreolLink.listAddress(folder)).reading { it.inputStream.bufferedReader().readText() }
        val ids = KreolLink.files(page)
        if (KreolPart.MODEL !in ids || KreolPart.LETTERS !in ids)
            throw Unusable("${KreolFiles.MODEL} and ${KreolFiles.LETTERS} are not in this folder.")
        val sources = ids.map { (part, id) -> source(part, id) }
        val target = TranscriptModelStore.dir(context, TranscriptModel.KREOL).apply { mkdirs() }
        val wanted = sources.filter { KreolLink.version(context, it.part) != it.version || !File(target, it.part.fileName).isFile }
        val names = wanted.map { partial(target, it) }.toSet()
        target.listFiles { file -> file.name.endsWith(PARTIAL) && file !in names }?.forEach(File::delete)
        val total = wanted.sumOf { it.bytes }
        if (StatFs(target.path).availableBytes < total - names.sumOf { it.length() } + SPARE_BYTES) throw Unusable("Not enough free space on this phone.")
        var before = 0L
        wanted.forEach { source ->
            fetch(source, partial(target, source)) { KreolImport.report(ImportState.Copying((before + it).toFloat() / total)) }
            before += source.bytes
        }
        // Put everything in place only once all of it is right, so a model never meets another one's letters.
        wanted.forEach { source ->
            val file = partial(target, source)
            if (KreolFiles.recognise(file) != source.part) {
                file.delete()
                throw Unusable("${source.part.fileName} in this folder isn't a complete Kreol model file.")
            }
        }
        wanted.forEach { source ->
            if (!partial(target, source).renameTo(File(target, source.part.fileName))) throw IOException("Could not keep ${source.part.fileName}")
            KreolLink.setVersion(context, source.part, source.version)
        }
        return wanted.size
    }

    /** The name holds the version, so half a file is never finished with the rest of a newer one. */
    private fun partial(folder: File, source: Source) =
        File(folder, source.part.fileName + "." + Integer.toHexString(source.version.hashCode()) + PARTIAL)

    private fun source(part: KreolPart, id: String): Source = open(KreolLink.fileAddress(id), from = 0, to = 0).reading { answer ->
        val bytes = answer.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
        val changed = answer.getHeaderField("Last-Modified")
        // Drive answers with a web page when a file is private or was downloaded too often.
        if (answer.responseCode != HttpURLConnection.HTTP_PARTIAL || bytes == null || changed == null)
            throw Unusable("Google Drive doesn't hand out ${part.fileName}. Check that anyone with the link can open it, or try again later.")
        if (bytes > BIGGEST) throw Unusable("${part.fileName} is too large.")
        Source(part, id, bytes, "$id $bytes $changed")
    }

    private fun fetch(source: Source, file: File, progress: (Long) -> Unit) {
        if (file.length() > source.bytes) file.delete()
        if (file.length() == source.bytes) return
        open(KreolLink.fileAddress(source.id), from = file.length()).reading { answer ->
            if (answer.responseCode != HttpURLConnection.HTTP_PARTIAL) throw IOException("HTTP ${answer.responseCode}")
            var got = file.length()
            var told = got
            progress(got)
            answer.inputStream.use { input ->
                FileOutputStream(file, true).use { output ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        if (isStopped) throw CancellationException("Download stopped")
                        val read = input.read(buffer)
                        if (read < 0) break
                        got += read
                        if (got > source.bytes) throw IOException("Too much data")
                        output.write(buffer, 0, read)
                        if (got - told > 1_500_000L) { told = got; progress(got) }
                    }
                    output.fd.sync()
                }
            }
            if (got < source.bytes) throw IOException("Connection closed early")
        }
    }

    private fun open(address: String, from: Long? = null, to: Long? = null): HttpURLConnection =
        (URL(address).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            if (from != null) setRequestProperty("Range", "bytes=$from-${to ?: ""}")
        }

    private inline fun <T> HttpURLConnection.reading(use: (HttpURLConnection) -> T): T = try {
        when (responseCode) {
            HttpURLConnection.HTTP_NOT_FOUND, HttpURLConnection.HTTP_FORBIDDEN, HttpURLConnection.HTTP_UNAUTHORIZED ->
                throw Unusable("Google Drive can't open this. Check that anyone with the link can open the folder.")
            in 400..599 -> throw IOException("HTTP $responseCode")
        }
        use(this)
    } finally {
        disconnect()
    }

    companion object {
        private const val NAME = "vrec-kreol-model"
        private const val PARTIAL = ".partial"
        private const val SPARE_BYTES = 200_000_000L
        private const val BIGGEST = 1_500_000_000L

        fun start(context: Context) {
            KreolImport.report(ImportState.Waiting)
            val network = if (Transcripts.mobileData(context)) NetworkType.CONNECTED else NetworkType.UNMETERED
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<KreolLinkWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
                    .build())
        }

        fun cancel(context: Context) { WorkManager.getInstance(context).cancelUniqueWork(NAME) }
    }
}
