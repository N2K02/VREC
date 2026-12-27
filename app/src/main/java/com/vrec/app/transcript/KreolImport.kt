package com.vrec.app.transcript

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import com.vrec.app.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.coroutines.coroutineContext

/** The three files that make up the Kreol model. They are recognised by content, not by name. */
internal enum class KreolPart(val fileName: String) { MODEL(KreolFiles.MODEL), LETTERS(KreolFiles.LETTERS), WORDS(KreolFiles.WORDS) }

internal object KreolFiles {
    const val MODEL = "model.int8.onnx"
    const val LETTERS = "tokens.txt"
    const val WORDS = "kreol-words.lm"
    private const val BIGGEST_LETTERS = 10_000L
    /** The model names itself at the very end, so a copy that broke off is never accepted. */
    private const val SIGNATURE = "VREC Kreol Morisien"

    /** Which part a file is, or null when it isn't a complete one. */
    fun recognise(file: File): KreolPart? = runCatching {
        val start = file.inputStream().use { input -> ByteArray(2).also { input.read(it) } }
        when {
            start[0] == 0x1f.toByte() && start[1] == 0x8b.toByte() -> KreolPart.WORDS.takeIf { KreolWords.read(file); true }
            file.length() <= BIGGEST_LETTERS -> KreolPart.LETTERS.takeIf { KreolLetters.parse(file.readText()) != null }
            else -> KreolPart.MODEL.takeIf { file.ending(SIGNATURE.length) == SIGNATURE }
        }
    }.getOrNull()

    private fun File.ending(count: Int): String = RandomAccessFile(this, "r").use { input ->
        input.seek(length() - count)
        String(ByteArray(count).also(input::readFully), Charsets.UTF_8)
    }
}

internal sealed interface ImportState {
    data object Idle : ImportState
    /** A download from the person's link that can't go on right now. */
    data object Waiting : ImportState
    data class Copying(val part: Float) : ImportState
    data class Done(val message: String) : ImportState
    data class Failed(val reason: String) : ImportState
}

/** Copies the Kreol model from files the person picked into VREC's private storage. */
internal object KreolImport {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val current = MutableStateFlow<ImportState>(ImportState.Idle)
    private var job: Job? = null
    val state: StateFlow<ImportState> = current

    @Synchronized fun start(context: Context, files: List<Uri>) {
        if (files.isEmpty() || job?.isActive == true) return
        val app = context.applicationContext
        current.value = ImportState.Copying(0f)
        job = scope.launch {
            current.value = try {
                val found = copy(app, files)
                Log.i("Kreol model files imported: ${found.joinToString { it.name }}")
                Transcripts.refresh(app)
                ImportState.Done(message(found, TranscriptModelStore.missingKreol(app)))
            } catch (cancelled: CancellationException) {
                current.value = ImportState.Idle
                throw cancelled
            } catch (error: Exception) {
                Log.w("Kreol model could not be imported", error)
                ImportState.Failed((error as? Refused)?.message ?: "The files could not be read. Check the connection and try again.")
            } finally {
                leftovers(app).forEach(File::delete)
            }
        }
    }

    @Synchronized fun cancel(context: Context) {
        job?.cancel()
        KreolLinkWorker.cancel(context)
        if (current.value is ImportState.Copying || current.value == ImportState.Waiting) current.value = ImportState.Idle
    }

    internal fun report(state: ImportState) { current.value = state }

    /** What to tell the person once the chosen files are in. */
    fun message(found: Set<KreolPart>, missing: Set<KreolPart>): String = when {
        found.isEmpty() -> "None of these files belong to the Kreol model."
        KreolPart.MODEL in missing || KreolPart.LETTERS in missing ->
            "Imported. Still needed: " + missing.filter { it != KreolPart.WORDS }.joinToString(" and ") { it.fileName } + "."
        KreolPart.WORDS in missing -> "Imported. Add ${KreolFiles.WORDS} for better spelling."
        else -> "Imported."
    }

    private class Refused(message: String) : IOException(message)

    private fun leftovers(context: Context) =
        TranscriptModelStore.dir(context, TranscriptModel.KREOL).listFiles { file -> file.name.endsWith(".importing") }.orEmpty().toList()

    private suspend fun copy(context: Context, files: List<Uri>): Set<KreolPart> {
        val folder = TranscriptModelStore.dir(context, TranscriptModel.KREOL).apply { mkdirs() }
        val sizes = files.map { size(context, it) }
        val total = sizes.sum()
        if (StatFs(folder.path).availableBytes < total + SPARE_BYTES) throw Refused("Not enough free space on this phone.")
        var copied = 0L
        val ready = files.mapIndexed { index, uri ->
            val target = File(folder, "$index.importing")
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Nothing to read")
            input.use {
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        copied += read
                        if (total > 0) current.value = ImportState.Copying((copied.toFloat() / total).coerceIn(0f, 1f))
                    }
                    output.fd.sync()
                }
            }
            target to KreolFiles.recognise(target)
        }
        if (ready.any { it.second == null })
            throw Refused("One of these files isn't a complete Kreol model file. Choose ${KreolFiles.MODEL}, ${KreolFiles.LETTERS} and ${KreolFiles.WORDS}.")
        ready.forEach { (file, part) ->
            if (!file.renameTo(File(folder, part!!.fileName))) throw IOException("Could not keep ${part.fileName}")
            KreolLink.setVersion(context, part, null)
        }
        return ready.mapNotNullTo(mutableSetOf()) { it.second }
    }

    private fun size(context: Context, uri: Uri): Long = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else 0L
        }
    }.getOrNull() ?: 0L

    private const val SPARE_BYTES = 200_000_000L
}
