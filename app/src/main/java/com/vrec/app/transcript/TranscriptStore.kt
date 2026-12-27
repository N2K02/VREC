package com.vrec.app.transcript

import android.content.Context
import android.util.AtomicFile
import com.vrec.app.recording.RecordingStore
import org.json.JSONObject
import java.io.File

/**
 * Transcripts live in VREC's private storage. They are never part of a shared recording, and
 * they are erased together with the recording they belong to.
 */
object TranscriptStore {
    private fun dir(context: Context) = File(context.filesDir, "transcripts")
    private fun fileFor(context: Context, audioName: String) = File(dir(context), "$audioName.json")

    /** A transcript of other audio that once had the same name doesn't count. */
    fun read(context: Context, audio: File): Transcript? =
        readText(fileFor(context, audio.name))?.let(Transcript::fromJson)?.takeIf { it.audioBytes == audio.length() }

    fun write(context: Context, audio: File, transcript: Transcript): Boolean =
        writeText(fileFor(context, audio.name), transcript.toJson())

    /** Saves a corrected line, unless the transcript has changed since [shown]. */
    fun correct(context: Context, audio: File, shown: Transcript, index: Int, text: String): Boolean {
        if (read(context, audio) != shown) return false
        return write(context, audio, shown.corrected(index, text)).also { if (it) Transcripts.announce(context) }
    }

    fun delete(context: Context, audioName: String) {
        AtomicFile(fileFor(context, audioName)).delete()
        TranscriptQueue.remove(context, audioName)
    }

    /** Erase transcripts and waiting work whose recording is gone from the library and the trash. */
    fun prune(context: Context, audioNames: Set<String>) {
        dir(context).listFiles { f -> f.isFile && f.name.endsWith(".json") }?.forEach { file ->
            if (file.name.removeSuffix(".json") !in audioNames) AtomicFile(file).delete()
        }
        TranscriptQueue.names(context).filter { it !in audioNames }.forEach { TranscriptQueue.remove(context, it) }
    }

    internal fun readText(file: File): String? = runCatching {
        AtomicFile(file).openRead().bufferedReader().use { it.readText() }
    }.getOrNull()

    internal fun writeText(file: File, text: String): Boolean {
        file.parentFile?.mkdirs()
        val atomic = AtomicFile(file)
        val stream = runCatching { atomic.startWrite() }.getOrNull() ?: return false
        return try {
            stream.write(text.toByteArray())
            atomic.finishWrite(stream)
            true
        } catch (error: Exception) {
            atomic.failWrite(stream)
            false
        }
    }
}

/** When a recording may be transcribed. */
internal enum class TranscriptTurn(val jobId: Int) {
    /** The person asked for it and is waiting. */
    NOW(2_000_000_101),
    /** A call that just ended: soon, unless the battery is low. */
    NEW(2_000_000_102),
    /** Recordings from before: only while charging. */
    OLDER(2_000_000_103),
}

internal data class TranscriptRequest(
    val audioName: String, val turn: TranscriptTurn, val modelId: String, val language: String,
    /** Starts since the last bit of progress. A recording that keeps failing must not run forever. */
    val tries: Int = 0,
) {
    val hopeless: Boolean get() = tries >= MAX_TRIES

    fun toJson(): String = JSONObject().put("turn", turn.name).put("model", modelId)
        .put("language", language).put("tries", tries).toString()

    companion object {
        const val MAX_TRIES = 3
        fun fromJson(audioName: String, text: String): TranscriptRequest? = runCatching {
            val json = JSONObject(text)
            TranscriptRequest(audioName, TranscriptTurn.valueOf(json.getString("turn")),
                json.getString("model"), json.getString("language"), json.getInt("tries"))
        }.getOrNull()
    }
}

/** Waiting work as one small file each, because the app and the speech process both use it. */
internal object TranscriptQueue {
    private const val END = ".job"
    private fun dir(context: Context) = File(context.filesDir, "transcripts/queue")
    private fun fileFor(context: Context, name: String) = File(dir(context), name + END)

    fun put(context: Context, request: TranscriptRequest): Boolean =
        TranscriptStore.writeText(fileFor(context, request.audioName), request.toJson())

    fun get(context: Context, audioName: String): TranscriptRequest? =
        TranscriptStore.readText(fileFor(context, audioName))?.let { TranscriptRequest.fromJson(audioName, it) }

    fun remove(context: Context, audioName: String) { AtomicFile(fileFor(context, audioName)).delete() }

    fun names(context: Context): List<String> = files(context).map { it.name.removeSuffix(END) }

    /** The newest call first: that is the one somebody is likely to open. */
    fun next(context: Context, turn: TranscriptTurn): TranscriptRequest? =
        names(context).sortedDescending().firstNotNullOfOrNull { name -> get(context, name)?.takeIf { it.turn == turn } }

    fun turns(context: Context): Set<TranscriptTurn> = names(context).mapNotNullTo(mutableSetOf()) { get(context, it)?.turn }

    private fun files(context: Context): List<File> =
        dir(context).listFiles { f -> f.isFile && f.name.endsWith(END) }?.toList().orEmpty()

    fun audio(context: Context, request: TranscriptRequest): File? =
        File(RecordingStore.dir(context), request.audioName)
            .takeIf { request.audioName == File(request.audioName).name && it.isFile }
}
