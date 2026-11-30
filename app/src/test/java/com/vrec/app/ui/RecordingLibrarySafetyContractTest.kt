package com.vrec.app.ui

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingLibrarySafetyContractTest {
    private fun source(path: String): String {
        val relative = "app/src/main/java/com/vrec/app/$path"
        return sequenceOf(File(relative), File("../$relative"))
            .first { it.isFile }.readText()
    }

    @Test fun trashedQueryDoesNotPurgeAndTrashUsesSeparateLazyView() {
        val store = source("recording/Recordings.kt")
        val read = store.substringAfter("fun trashed(").substringBefore("fun moveToTrash(")
        assertFalse(read.contains("purgeTrash("))
        val library = source("ui/RecordingsList.kt")
        assertTrue(library.contains("withContext(Dispatchers.IO) { RecordingStore.list(context) }"))
        val trash = library.substringAfter("private fun RecentlyDeletedRecordings(")
            .substringBefore("private fun RecordingRow(")
        assertTrue(trash.contains("withContext(Dispatchers.IO) { RecordingStore.trashed(context) }"))
        assertTrue(trash.contains("LazyColumn("))
        assertTrue(library.contains("RecordingStore.purgeTrash(context)"))
        assertTrue(source("recording/RecordingCleanupWorker.kt").contains("RecordingStore.purgeTrash("))
    }

    @Test fun guidedRecordingAndDestructiveConfirmationUseExactTargets() {
        val library = source("ui/RecordingsList.kt")
        assertTrue(library.contains("it.file.absolutePath == initialRecordingPath"))
        val confirm = library.substringAfter("trashRequest?.let { request ->")
            .substringBefore("private fun RecentlyDeletedRecordings(")
        assertTrue(confirm.contains("val targets = request.targets"))
        assertTrue(confirm.contains("targets.count { !RecordingStore.moveToTrash(context, it) }"))
        assertFalse(confirm.contains("recordings.filter"))
        val store = source("recording/Recordings.kt")
        val move = store.substringAfter("fun moveToTrash(").substringBefore("fun restore(")
        assertTrue(move.contains("isIn(source, recordingsPath(context))"))
        assertTrue(move.contains("matchesAudioSnapshot(recording)"))
    }
}
