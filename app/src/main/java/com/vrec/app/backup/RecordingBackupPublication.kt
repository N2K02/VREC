package com.vrec.app.backup

import java.io.File
import java.io.InputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** Publishes verified bytes into VREC-owned storage under the shell import mutex. */
internal object RecordingBackupPublication {
    /** Returns the paths owned by this import, or null if any destination was already occupied. */
    fun publish(
        directory: File,
        entry: RecordingBackupArchive.Entry,
        audio: InputStream,
        checkActive: () -> Unit,
    ): List<File>? {
        require(RecordingBackupArchive.isSupportedName(entry.name))
        val file = File(directory, entry.name)
        val sidecar = File(directory, entry.name + ".json")
        val reservedPaths = listOf(file, sidecar, File(sidecar.path + ".new"), File(sidecar.path + ".bak"))
        fun occupied() = reservedPaths.any { Files.exists(it.toPath(), NOFOLLOW_LINKS) }
        if (occupied()) return null

        // Hidden same-filesystem siblings are never included in RecordingStore.list.
        // Abrupt process death may leave a hidden stage or an unmatched sidecar,
        // but does not leave a visible partially written audio file.
        val stagedAudio = File.createTempFile(".vrec-restore-", ".stage", directory)
        var stagedSidecar: File? = null
        val owned = mutableListOf<File>()
        var completed = false
        try {
            stagedAudio.outputStream().use { out ->
                RecordingBackupArchive.copyExactly(audio, out, entry.bytes, checkActive)
                if (entry.timestamp > 0) stagedAudio.setLastModified(entry.timestamp)
                out.fd.sync()
            }
            entry.metadata?.let { metadata ->
                val temp = File.createTempFile(".vrec-restore-", ".stage", directory)
                stagedSidecar = temp
                temp.outputStream().use { out ->
                    out.write(metadata)
                    out.fd.sync()
                }
            }
            checkActive()
            if (occupied()) return null
            // Do not use ATOMIC_MOVE or REPLACE_EXISTING: the former may
            // replace a target depending on the filesystem implementation.
            stagedSidecar?.let { temp ->
                Files.move(temp.toPath(), sidecar.toPath())
                owned += sidecar
            }
            // Publish audio last: visible recordings already have their complete sidecar.
            Files.move(stagedAudio.toPath(), file.toPath())
            owned += file
            completed = true
            return owned
        } catch (_: FileAlreadyExistsException) {
            return null
        } finally {
            if (!completed) owned.asReversed().forEach(File::delete)
            stagedAudio.delete()
            stagedSidecar?.delete()
        }
    }
}
