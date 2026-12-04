package com.vrec.app.recording

import java.io.File
import java.nio.file.Files

/** Publish metadata before audio. Recovery only owns sidecars marked for this importer. */
internal object ShellRecordingPublication {
    fun publish(
        staged: File,
        destination: File,
        sidecar: (File) -> File,
        verified: (File) -> Boolean,
        recoverableSidecar: (File) -> Boolean,
        move: (File, File) -> Unit = { from, to -> Files.move(from.toPath(), to.toPath()) },
    ) {
        check(verified(staged)) { "Incomplete staged recording" }
        check(!destination.exists()) { "Recording destination already exists" }
        val destinationMeta = sidecar(destination)
        // A process death between moves leaves a sidecar, not a visible recording.
        if (destinationMeta.exists() && recoverableSidecar(destination)) {
            Files.delete(destinationMeta.toPath())
        }
        move(sidecar(staged), destinationMeta)
        try {
            move(staged, destination)
        } catch (failure: Exception) {
            runCatching { Files.deleteIfExists(destinationMeta.toPath()) }
            throw failure
        }
        check(verified(destination)) { "Published recording could not be verified" }
    }
}
