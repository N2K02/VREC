package com.vrec.app.backup

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import com.vrec.app.calls.CallMonitor
import com.vrec.app.experimental.daemon.ExperimentalCaptureDaemon
import com.vrec.app.recording.AdbFallbackNotice
import com.vrec.app.recording.RecordingService
import com.vrec.app.recording.RecordingStore
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import javax.crypto.AEADBadTagException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

internal object LocalRecordingBackup {
    data class Restored(val added: Int, val skipped: Int)
    class Busy : IOException("Finish the current recording before starting a backup or restore.")
    class NoRecordings : IOException("There are no saved recordings to back up.")
    class InvalidBackup : IOException("Could not open this backup. Check the passphrase and whether the file is complete.")
    private val operations = Mutex()
    private const val CHUNK = 64 * 1024
    private const val META_LIMIT = 256 * 1024

    private fun checkIdle() {
        if (CallMonitor.hasLiveCall() || CallMonitor.isRecording ||
            AdbFallbackNotice.enhancedActive.value ||
            RecordingService.state.value !is RecordingService.State.Idle) throw Busy()
    }

    suspend fun export(context: Context, uri: Uri, password: CharArray): Int = withContext(Dispatchers.IO) {
        operations.withLock {
            checkIdle()
            if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw IOException("Invalid document")
            val job = currentCoroutineContext()
            val directory = storageDirectory(context)
            val recordings = directory.listFiles() ?: throw IOException("Could not read saved recordings")
            val sources = recordings.filter { file ->
                file.isFile && (file.extension.equals("ogg", true) || file.extension.equals("m4a", true))
            }.map { file ->
                if (!Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) ||
                    file.canonicalFile.parentFile != directory || !RecordingBackupArchive.isSupportedName(file.name))
                    throw IOException("A recording filename is unsupported")
                RecordingBackupArchive.Source(file.name, file.lastModified(), file.length(),
                    readMetadata = { readSidecar(file) },
                    open = { Files.newInputStream(file.toPath(), NOFOLLOW_LINKS).buffered() })
            }
            if (sources.isEmpty()) throw NoRecordings()
            val output = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Could not create backup")
            output.buffered().use {
                RecordingBackupArchive.write(it, password, sources) { job.ensureActive(); checkIdle() }
            }
            sources.size
        }
    }

    suspend fun restore(context: Context, uri: Uri, password: CharArray): Restored = withContext(Dispatchers.IO) {
        operations.withLock {
            checkIdle()
            if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw IOException("Invalid document")
            val job = currentCoroutineContext()
            // Make an immutable private copy of the ciphertext. No extracted
            // plaintext is written to cache and a provider cannot swap the
            // source between validation and import.
            val copy = File.createTempFile("vrec-restore-", ".encrypted", context.cacheDir)
            try {
                val source = context.contentResolver.openInputStream(uri) ?: throw InvalidBackup()
                source.buffered().use { from ->
                    copy.outputStream().buffered().use { to ->
                        val buffer = ByteArray(CHUNK)
                        var bytes = 0L
                        while (true) {
                            job.ensureActive()
                            val n = from.read(buffer)
                            if (n < 0) break
                            bytes += n
                            if (bytes > RecordingBackupArchive.MAX_FILE) throw InvalidBackup()
                            to.write(buffer, 0, n)
                        }
                    }
                }
                try {
                    copy.inputStream().buffered().use { input ->
                        RecordingBackupArchive.read(input, password, { job.ensureActive() }) { entry, _ ->
                            entry.metadata?.let { validateMetadata(it, it.size) }
                        }
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (bad: IOException) {
                    throw InvalidBackup()
                } catch (bad: AEADBadTagException) {
                    throw InvalidBackup()
                } catch (bad: JSONException) {
                    throw InvalidBackup()
                }
                ExperimentalCaptureDaemon.coordinateRecordingImport {
                    checkIdle()
                    val directory = storageDirectory(context)
                    val created = mutableListOf<File>()
                    var added = 0
                    var skipped = 0
                    try {
                        copy.inputStream().buffered().use { input ->
                            RecordingBackupArchive.read(input, password, { job.ensureActive(); checkIdle() }) { entry, audio ->
                                val paths = RecordingBackupPublication.publish(directory, entry, audio) {
                                    job.ensureActive()
                                    checkIdle()
                                }
                                if (paths == null) skipped++
                                else {
                                    created.addAll(paths)
                                    added++
                                }
                            }
                        }
                    } catch (error: Exception) {
                        created.asReversed().forEach(File::delete)
                        throw error
                    }
                    if (added > 0) {
                        RecordingStore.notifySaved()
                    }
                    Restored(added, skipped)
                }
            } finally {
                copy.delete()
            }
        }
    }

    private fun storageDirectory(context: Context): File {
        if (context.getExternalFilesDir(null) == null) throw IOException("Recording storage is unavailable")
        val directory = RecordingStore.dir(context)
        if (!Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS))
            throw IOException("Recording storage is unavailable")
        return directory.canonicalFile
    }

    private fun readSidecar(file: File): ByteArray? {
        val sidecar = File(file.parentFile, file.name + ".json")
        val atomicFiles = listOf(sidecar, File(sidecar.path + ".bak"), File(sidecar.path + ".new"))
        if (atomicFiles.any { Files.exists(it.toPath(), NOFOLLOW_LINKS) &&
                !Files.isRegularFile(it.toPath(), NOFOLLOW_LINKS) })
            throw IOException("Recording metadata was not a local file")
        return try {
            AtomicFile(sidecar).openRead().use { input ->
                val buffer = ByteArray(META_LIMIT + 1)
                try {
                    var used = 0
                    while (used < buffer.size) {
                        val read = input.read(buffer, used, buffer.size - used)
                        if (read < 0) break
                        used += read
                    }
                    if (used > META_LIMIT) throw IOException("Recording metadata exceeds the backup limit")
                    if (used == 0) {
                        null
                    } else {
                        validateMetadata(buffer, used)
                        buffer.copyOf(used)
                    }
                } finally { buffer.fill(0) }
            }
        } catch (error: FileNotFoundException) {
            if (sidecar.exists() || File(sidecar.path + ".bak").exists()) throw error
            null
        }
    }

    private fun validateMetadata(bytes: ByteArray, length: Int) {
        // Android's JSONTokener descends recursively. Bound nesting before
        // parsing an otherwise small but adversarial authenticated sidecar.
        var nesting = 0
        var quoted = false
        var escaped = false
        for (offset in 0 until length) {
            val value = bytes[offset].toInt().toChar()
            if (quoted) {
                if (escaped) escaped = false
                else if (value == '\\') escaped = true
                else if (value == '"') quoted = false
            } else {
                when (value) {
                    '"' -> quoted = true
                    '{', '[' -> if (++nesting > 32) throw IOException("Recording metadata is too deeply nested")
                    '}', ']' -> if (--nesting < 0) throw IOException("Invalid recording metadata")
                    ',', ':', '+', '-', '.', in '0'..'9',
                    'e', 'E', 't', 'r', 'u', 'f', 'a', 'l', 's', 'n',
                    ' ', '\t', '\r', '\n' -> Unit
                    // JSONTokener also accepts comments and single-quoted
                    // strings. Disallow those, so its nesting matches ours.
                    else -> throw IOException("Invalid recording metadata")
                }
            }
        }
        if (nesting != 0 || quoted) throw IOException("Invalid recording metadata")
        val parser = JSONTokener(String(bytes, 0, length, Charsets.UTF_8))
        if (parser.nextValue() !is JSONObject || parser.nextClean() != '\u0000')
            throw IOException("Invalid recording metadata")
    }
}
