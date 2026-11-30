package com.vrec.app.backup

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class RecordingBackupPublicationTest {
    private val bytes = ByteArray(140_000) { (it % 200).toByte() }
    private val details = """{"favorite":true}""".toByteArray()
    private val entry = RecordingBackupArchive.Entry("record.ogg", 0, bytes.size.toLong(), details)

    private fun withDirectory(block: (File) -> Unit) {
        val directory = Files.createTempDirectory("vrec-publication-test").toFile()
        try { block(directory) } finally { directory.deleteRecursively() }
    }

    @Test fun audioAndSidecarRemainInvisibleUntilFullyWritten() = withDirectory { directory ->
        val audio = File(directory, entry.name)
        val sidecar = File(directory, entry.name + ".json")
        val paths = RecordingBackupPublication.publish(directory, entry, bytes.inputStream()) {
            assertFalse(audio.exists())
            assertFalse(sidecar.exists())
        }
        assertEquals(listOf(sidecar, audio), paths)
        assertArrayEquals(details, sidecar.readBytes())
        assertArrayEquals(bytes, audio.readBytes())
        assertEquals(setOf(audio, sidecar), directory.listFiles()!!.toSet())
    }

    @Test fun existingFileAndUnresolvedSymlinkAreNeverReplaced() = withDirectory { directory ->
        val existing = File(directory, entry.name).apply { writeText("existing") }
        assertNull(RecordingBackupPublication.publish(directory, entry, bytes.inputStream()) {})
        assertEquals("existing", existing.readText())
        existing.delete()
        val sidecar = File(directory, entry.name + ".json")
        Files.createSymbolicLink(sidecar.toPath(), File(directory, "missing").toPath())
        assertNull(RecordingBackupPublication.publish(directory, entry, bytes.inputStream()) {})
        assertTrue(Files.isSymbolicLink(sidecar.toPath()))
        assertFalse(existing.exists())
    }

    @Test fun lateCollisionLeavesExternalFileUntouchedAndCleansStages() = withDirectory { directory ->
        val audio = File(directory, entry.name)
        assertNull(RecordingBackupPublication.publish(directory, entry, bytes.inputStream()) {
            if (directory.listFiles()!!.count { it.name.startsWith(".vrec-restore-") } == 2)
                audio.writeText("late recording")
        })
        assertEquals("late recording", audio.readText())
        assertEquals(listOf(audio), directory.listFiles()!!.toList())
    }

    @Test fun truncationAndCancellationLeaveNoFiles() = withDirectory { directory ->
        assertThrows(IOException::class.java) {
            RecordingBackupPublication.publish(directory, entry, byteArrayOf(1).inputStream()) {}
        }
        assertTrue(directory.listFiles()!!.isEmpty())
        var chunks = 0
        assertThrows(CancellationException::class.java) {
            RecordingBackupPublication.publish(directory, entry, bytes.inputStream()) {
                if (++chunks == 2) throw CancellationException()
            }
        }
        assertTrue(directory.listFiles()!!.isEmpty())
    }
}
