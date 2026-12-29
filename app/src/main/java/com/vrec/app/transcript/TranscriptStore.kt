package com.vrec.app.transcript

import android.content.Context
import com.vrec.app.recording.RecordingStore
import org.json.JSONObject
import java.io.File

/**
 * Transcripts live in VREC's private storage. They are never part of a shared recording, and
 * they are erased together with the recording they belong to.
 */
internal object TranscriptStore {
    fun files(context: Context) = TranscriptFiles(File(context.filesDir, "transcripts"),
        RecordingStore.recordingsPath(context), RecordingStore.trashDir(context))

    fun read(context: Context, audio: File): Transcript? = files(context).transcript(audio.name, audio.length())

    fun request(context: Context, audioName: String): TranscriptRequest? = files(context).request(audioName)

    /** The recording was deleted for good, and what was said in it must go too. */
    fun recordingDeleted(context: Context, audioName: String) = files(context).recordingDeleted(audioName)

    fun prune(context: Context) = files(context).prune()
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
    /** Changes with every new request and every start, see [TranscriptFiles]. */
    val id: String = "",
) {
    val hopeless: Boolean get() = tries >= MAX_TRIES

    fun toJson(): String = JSONObject().put("turn", turn.name).put("model", modelId)
        .put("language", language).put("tries", tries).put("id", id).toString()

    companion object {
        const val MAX_TRIES = 3
        fun fromJson(audioName: String, text: String): TranscriptRequest? = runCatching {
            val json = JSONObject(text)
            TranscriptRequest(audioName, TranscriptTurn.valueOf(json.getString("turn")),
                json.getString("model"), json.getString("language"), json.getInt("tries"), json.optString("id"))
        }.getOrNull()
    }
}
