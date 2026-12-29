package com.vrec.app.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** A recording that was deleted leaves nothing behind, and nothing brings it back. */
class DeletedRecordingLeftoversTest {
    @get:Rule val folder = TemporaryFolder()

    private fun names(dir: File) = dir.list().orEmpty().sorted()

    @Test fun previewsGoWithTheirRecording() {
        val library = folder.newFolder("recordings"); val cache = folder.newFolder("cache"); val trash = folder.newFolder("trash")
        val kept = File(library, "kept.ogg").apply { writeText("kept") }
        val gone = File(library, "gone.ogg").apply { writeText("gone!") }
        listOf(kept, gone).forEach { File(cache, WaveformFiles.name(it)).writeText("peaks") }
        File(cache, WaveformFiles.name(gone) + ".new").writeText("half")
        WaveformFiles.prune(cache, library)
        assertEquals(3, names(cache).size)
        assertTrue(gone.renameTo(File(trash, "gone.ogg")))
        WaveformFiles.prune(cache, library)
        assertEquals(listOf(WaveformFiles.name(kept)), names(cache))
        // Storage that can't be read says nothing about which recordings exist.
        WaveformFiles.prune(cache, File(folder.root, "missing"))
        assertEquals(1, names(cache).size)
    }

    @Test fun detailsInTheTrashWithoutTheirAudioAreFound() {
        val trash = folder.newFolder("trash")
        listOf("a.ogg", "a.ogg.json", "b.ogg.json", "c.m4a.json.new", "c.m4a.json.bak", "note.txt").forEach { File(trash, it).writeText("x") }
        assertEquals(listOf("b.ogg.json", "c.m4a.json.bak", "c.m4a.json.new"), RecordingTrashFiles.orphanDetails(trash).map { it.name }.sorted())
        assertEquals(emptyList<File>(), RecordingTrashFiles.orphanDetails(File(folder.root, "missing")))
    }

    @Test fun aDeletedRecordingIsNotImportedAgain() {
        val file = File(folder.root, "shell_imported")
        val name = "vrec_rec_20260101090000_in.dat"
        assertFalse("Never imported: import it", ShellRemovals(file).deletedSince(name, inLibrary = false))
        ShellRemovals(file).imported(name); ShellRemovals(file).imported(name); ShellRemovals(file).imported("other.dat")
        assertFalse("Still in the library: the usual check decides", ShellRemovals(file).deletedSince(name, inLibrary = true))
        assertTrue("Also after a restart", ShellRemovals(file).deletedSince(name, inLibrary = false))
        ShellRemovals(file).confirmed(name)
        assertFalse(ShellRemovals(file).deletedSince(name, inLibrary = false))
        ShellRemovals(file).confirmed("other.dat")
        assertEquals("Nothing is remembered once the helper confirmed", emptyList<String>(), names(folder.root))
    }

    @Test fun deletingAndImportingUseTheseRules() {
        fun source(path: String) = listOf(File("app/src/main/java/com/vrec/app/$path"), File("src/main/java/com/vrec/app/$path"))
            .first { it.isFile }.readText()
        val delete = source("recording/Recordings.kt").substringAfter("fun deleteTrashed(").substringBefore("fun purgeTrash(")
        val audio = delete.indexOf("deleteAudio(recording.file)")
        assertTrue("The audio goes first", audio >= 0 && delete.indexOf("recordingDeleted(") > audio)
        val purge = source("recording/Recordings.kt").substringAfter("fun purgeTrash(").substringBefore("private fun isAudioFile")
        assertTrue(purge.indexOf("TranscriptStore.prune(context)") > purge.indexOf("deleteAudio(audio)"))
        assertTrue(purge.contains("RecordingWaveform.prune(") && purge.contains("orphanDetails("))
        val import = source("experimental/daemon/ExperimentalCaptureDaemon.kt").substringAfter("suspend fun collect(").substringBefore("private fun hasReadableOpus")
        val published = import.indexOf("publishShellImport(temp, dest)")
        // Marked only once the copy in the library is complete, or a failed import could lose the original.
        assertTrue(import.indexOf("removals.imported(name)") > published)
        assertTrue(import.indexOf("removals.deletedSince(name") in 0 until published)
        assertEquals("Every confirmed removal of an imported original is noted", 3, Regex("removals\\.confirmed\\(name\\)").findAll(import).count())
    }

    @Test fun aPreviewMadeDuringTheDeletionIsRemovedAgain() {
        fun source(path: String) = listOf(File("app/src/main/java/com/vrec/app/$path"), File("src/main/java/com/vrec/app/$path"))
            .first { it.isFile }.readText()
        val prepare = source("recording/RecordingWaveform.kt").substringAfter("fun prepare(").substringBefore("fun isReady(")
        val written = prepare.indexOf("atomic.finishWrite(output)")
        val checked = prepare.indexOf("if (!file.isFile || WaveformFiles.identity(file) != before) atomic.delete()")
        assertTrue("Looked at again once it is written", written in 0 until checked)
        // Restoring asks for the rest of the transcript, and only after the audio is back.
        val restore = source("recording/Recordings.kt").substringAfter("fun restore(").substringBefore("fun deleteTrashed(")
        assertTrue(restore.indexOf("Transcripts.onRecordingRestored(context)") > restore.indexOf("RecordingTrashFiles.move("))
    }
}
