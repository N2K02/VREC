package com.vrec.app.recording

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ShellRecordingPublicationTest {
    @get:Rule val folder = TemporaryFolder()

    private fun meta(audio: File) = File(audio.parentFile, audio.name + ".json")
    private fun validate(audio: File): Boolean =
        audio.isFile && meta(audio).isFile && audio.readText() == meta(audio).readText()

    @Test fun truncatedAudioOrMissingMetadataIsNotPublished() {
        val stage = folder.newFile("stage").apply { writeText("cut") }
        val output = File(folder.root, "recording.ogg")
        fun publish() = ShellRecordingPublication.publish(stage, output, ::meta, ::validate, { false })
        assertThrows(IllegalStateException::class.java) { publish() }
        meta(stage).writeText("complete")
        assertThrows(IllegalStateException::class.java) { publish() }
        assertFalse(output.exists())
        assertFalse(meta(output).exists())
    }

    @Test fun failedAudioMoveKeepsStagedAudioAndAllowsRetry() {
        val stage = folder.newFile("stage").apply { writeText("complete") }
        val output = File(folder.root, "recording.ogg")
        meta(stage).writeText("complete")
        assertThrows(IOException::class.java) {
            ShellRecordingPublication.publish(stage, output, ::meta, ::validate, { false }) { from, to ->
                if (from == stage) throw IOException("synthetic storage error")
                Files.move(from.toPath(), to.toPath())
            }
        }
        assertTrue(stage.exists())
        assertFalse(output.exists())
        assertFalse(meta(output).exists())
        meta(stage).writeText("complete")
        ShellRecordingPublication.publish(stage, output, ::meta, ::validate, { false })
        assertTrue(validate(output))
    }

    @Test fun retryRecoversOwnedOrphanSidecarWithoutOverwritingAnExistingRecording() {
        val stage = folder.newFile("stage").apply { writeText("complete") }
        val output = File(folder.root, "recording.ogg")
        meta(stage).writeText("complete")
        meta(output).writeText("owned orphan")
        assertThrows(IOException::class.java) {
            ShellRecordingPublication.publish(stage, output, ::meta, ::validate, { false })
        }
        ShellRecordingPublication.publish(stage, output, ::meta, ::validate, { true })
        assertTrue(validate(output))
        val newStage = folder.newFile("other-stage").apply { writeText("other") }
        meta(newStage).writeText("other")
        assertThrows(IllegalStateException::class.java) {
            ShellRecordingPublication.publish(newStage, output, ::meta, ::validate, { true })
        }
        assertEquals("complete", output.readText())
    }
}
