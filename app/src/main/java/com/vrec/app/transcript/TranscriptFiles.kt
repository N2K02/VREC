package com.vrec.app.transcript

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.UUID

/** Where a recording is right now. */
internal enum class AudioPlace {
    LIBRARY, TRASH, GONE,
    /** The storage can't be read, which says nothing about the recording. */
    UNKNOWN,
}

/** What became of something the speech process wanted to save. */
internal enum class Saved {
    YES,
    /** The recording was deleted, or somebody asked for something newer. Nothing was written. */
    OUTDATED,
    FAILED,
}

/**
 * Transcripts and the work waiting for them, one small file each. The app and the speech process
 * both change them, so every change looks at the files again and writes while holding one lock.
 *
 * Whoever holds the current [TranscriptRequest.id] may write that recording's transcript. A new
 * request, a new start or another language gives it a new id, and deleting the recording removes
 * it, so work that began earlier can never overwrite newer work or bring something back.
 */
internal class TranscriptFiles(private val root: File, private val library: File, private val trash: File) {
    private val queue = File(root, "queue")

    // --- Recordings ---

    fun audio(name: String) = File(library, name)

    fun place(name: String): AudioPlace = when {
        name != File(name).name -> AudioPlace.GONE
        !readable(library) -> AudioPlace.UNKNOWN
        audio(name).isFile -> AudioPlace.LIBRARY
        trash.exists() && !readable(trash) -> AudioPlace.UNKNOWN
        File(trash, name).isFile -> AudioPlace.TRASH
        // Restoring may have moved it between the two looks.
        audio(name).isFile -> AudioPlace.LIBRARY
        else -> AudioPlace.GONE
    }

    private fun readable(folder: File) = folder.isDirectory && folder.canRead()

    // --- Reading ---

    /** A transcript of other audio that once had the same name doesn't count. */
    fun transcript(name: String, audioBytes: Long): Transcript? = saved(name)?.takeIf { it.audioBytes == audioBytes }

    fun request(name: String): TranscriptRequest? = readText(requestFile(name))?.let { TranscriptRequest.fromJson(name, it) }

    fun requests(): List<TranscriptRequest> = names(queue, REQUEST).mapNotNull(::request)

    /** Kinds of work that can go on now. A recording in the trash keeps its request until it is restored. */
    fun turns(): Set<TranscriptTurn> =
        requests().filter { place(it.audioName) == AudioPlace.LIBRARY }.mapTo(mutableSetOf()) { it.turn }

    /** The newest call first: that is the one somebody is likely to open. */
    fun next(turn: TranscriptTurn): TranscriptRequest? =
        requests().filter { it.turn == turn }.sortedByDescending { it.audioName }.firstOrNull {
            val place = place(it.audioName)
            if (place == AudioPlace.GONE) prune()
            place == AudioPlace.LIBRARY
        }

    // --- Asking ---

    /** The person asked: whatever was written or running before no longer counts. */
    fun askAgain(name: String, make: () -> TranscriptRequest): Boolean = locked {
        if (place(name) != AudioPlace.LIBRARY) return@locked false
        // Queue it first, so a full disk can't cost the transcript that is there.
        write(requestFile(name), make().copy(id = newId()).toJson()).also { if (it) erase(transcriptFile(name)) }
    }

    /** Fills a gap. Never touches a finished transcript, or a request that is waiting or running. */
    fun askIfMissing(name: String, make: () -> TranscriptRequest?): Boolean = locked {
        if (place(name) != AudioPlace.LIBRARY || request(name) != null ||
            transcript(name, audio(name).length())?.complete == true) return@locked false
        make()?.let { write(requestFile(name), it.copy(id = newId()).toJson()) } ?: false
    }

    /** Work that hasn't finished starts over in the new language, so a transcript has only one. */
    fun changeLanguage(code: String) = locked {
        requests().filter { it.language != code }.forEach {
            write(requestFile(it.audioName), it.copy(language = code, id = newId(), tries = 0).toJson())
            if (saved(it.audioName)?.complete == false) erase(transcriptFile(it.audioName))
        }
    }

    fun drop(which: (TranscriptRequest) -> Boolean) = locked {
        requests().filter(which).forEach { erase(requestFile(it.audioName)) }
    }

    // --- Writing, by the speech process ---

    /** Take on [waiting]; null when it changed meanwhile or needs no work any more. */
    fun claim(waiting: TranscriptRequest): TranscriptRequest? = locked {
        val name = waiting.audioName
        if (!current(waiting) || place(name) != AudioPlace.LIBRARY) return@locked null
        if (transcript(name, audio(name).length())?.complete == true) {
            // Stopped between saving the finished transcript and clearing the request.
            erase(requestFile(name))
            return@locked null
        }
        val mine = waiting.copy(id = newId(), tries = waiting.tries + 1)
        if (!write(requestFile(name), mine.toJson())) throw IOException("Transcript work could not be saved")
        mine
    }

    /** Saves only while [mine] is still the current request and its recording is still in the library. */
    fun save(mine: TranscriptRequest, transcript: Transcript): Saved = locked {
        val name = mine.audioName
        if (!current(mine)) return@locked Saved.OUTDATED
        if (place(name) != AudioPlace.LIBRARY || audio(name).length() != transcript.audioBytes) {
            // In the trash: goes on from here if it is restored.
            forgive(mine)
            return@locked Saved.OUTDATED
        }
        if (!write(transcriptFile(name), transcript.toJson())) return@locked Saved.FAILED
        if (transcript.complete) erase(requestFile(name)) else forgive(mine)
        Saved.YES
    }

    /** Interrupted, not broken: the next start doesn't count as another try. */
    fun interrupted(mine: TranscriptRequest) = locked { if (current(mine)) forgive(mine) }

    fun giveUp(mine: TranscriptRequest) = locked { if (current(mine)) erase(requestFile(mine.audioName)) }

    private fun current(mine: TranscriptRequest) = request(mine.audioName)?.id == mine.id

    private fun forgive(mine: TranscriptRequest) {
        request(mine.audioName)?.takeIf { it.tries > 0 }?.let { write(requestFile(it.audioName), it.copy(tries = 0).toJson()) }
    }

    // --- Erasing ---

    /** Call after a recording was deleted for good. */
    fun recordingDeleted(name: String) = locked {
        val other = when (place(name)) {
            AudioPlace.LIBRARY -> audio(name)
            AudioPlace.TRASH -> File(trash, name)
            else -> null
        }
        // A backup can bring a recording back under its old name while the first one is in the trash.
        if (other == null) eraseAll(name)
        else if (saved(name)?.audioBytes != other.length()) erase(transcriptFile(name))
    }

    /** Erase transcripts and waiting work whose recording is gone from the library and the trash. */
    fun prune() = locked {
        (names(root, TRANSCRIPT) + names(queue, REQUEST)).filter { place(it) == AudioPlace.GONE }.forEach(::eraseAll)
    }

    private fun eraseAll(name: String) {
        erase(transcriptFile(name))
        erase(requestFile(name))
    }

    // --- Files ---

    private fun transcriptFile(name: String) = File(root, name + TRANSCRIPT)
    private fun requestFile(name: String) = File(queue, name + REQUEST)
    private fun saved(name: String): Transcript? = readText(transcriptFile(name))?.let(Transcript::fromJson)

    /** Recordings that have a file here, also when only an unfinished or an older copy of it is left. */
    private fun names(folder: File, end: String): Set<String> = folder.listFiles { f -> f.isFile }.orEmpty()
        .map { it.name.removeSuffix(FRESH).removeSuffix(OLDER) }
        .filter { it.endsWith(end) }.mapTo(linkedSetOf()) { it.removeSuffix(end) }

    private fun readText(file: File): String? = runCatching {
        // Up to Android 10 earlier versions of VREC kept the last good copy next to the file while writing.
        (File(file.path + OLDER).takeIf { it.exists() } ?: file).readText()
    }.getOrNull()

    /** The old file stays until the new one is complete. */
    private fun write(file: File, text: String): Boolean {
        val fresh = File(file.path + FRESH)
        return try {
            file.parentFile?.mkdirs()
            FileOutputStream(fresh).use { it.write(text.toByteArray()); it.fd.sync() }
            if (!fresh.renameTo(file)) throw IOException("Could not replace a transcript file")
            File(file.path + OLDER).delete()
            true
        } catch (error: IOException) {
            fresh.delete()
            false
        }
    }

    private fun erase(file: File) = listOf(file, File(file.path + FRESH), File(file.path + OLDER)).forEach { it.delete() }

    /** One change at a time, across both of VREC's processes. Android frees the lock if a process ends. */
    private fun <T> locked(change: () -> T): T = synchronized(GATE) {
        root.mkdirs()
        val file = runCatching { RandomAccessFile(File(root, LOCK), "rw") }.getOrNull()
        try {
            // Only full or broken storage prevents the lock, and erasing must work even then.
            val lock = file?.let { runCatching { it.channel.lock() }.getOrNull() }
            try { change() } finally { runCatching { lock?.release() } }
        } finally {
            runCatching { file?.close() }
        }
    }

    companion object {
        private const val TRANSCRIPT = ".json"
        private const val REQUEST = ".job"
        private const val FRESH = ".new"
        private const val OLDER = ".bak"
        private const val LOCK = ".lock"
        private val GATE = Any()
        private fun newId() = UUID.randomUUID().toString()
    }
}
