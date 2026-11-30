package com.vrec.app.backup

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalRecordingBackupContractTest {
    private fun source(path: String): String =
        listOf(File("app/src/main/java/com/vrec/app", path), File("src/main/java/com/vrec/app", path))
            .first { it.isFile }.readText()

    @Test fun usesLocalOnlyDocumentPickersAndNeverPersistsPassphrases() {
        val page = source("ui/RecordingBackupPage.kt")
        assertTrue(page.contains("Intent.ACTION_CREATE_DOCUMENT"))
        assertTrue(page.contains("Intent.ACTION_OPEN_DOCUMENT"))
        assertTrue(Regex("Intent.EXTRA_LOCAL_ONLY, true").findAll(page).count() == 2)
        assertTrue(page.contains("PasswordVisualTransformation()"))
        assertTrue(page.contains("KeyboardType.Password"))
        assertFalse(page.contains("rememberSaveable"))
        assertFalse(page.contains("takePersistableUriPermission"))
        assertFalse(page.contains("Log."))
    }

    @Test fun restoreVerifiesAllCiphertextBeforePublishingAndNeverReplacesRecordingFiles() {
        val app = source("backup/LocalRecordingBackup.kt")
        val restore = app.substringAfter("suspend fun restore").substringBefore("private fun storageDirectory")
        val publish = restore.indexOf("coordinateRecordingImport")
        assertTrue(restore.indexOf("withContext(Dispatchers.IO)") in 1 until publish)
        assertTrue(restore.indexOf("context.cacheDir") in 1 until publish)
        assertTrue(restore.indexOf("RecordingBackupArchive.MAX_FILE") in 1 until publish)
        assertTrue(restore.indexOf("RecordingBackupArchive.read(") in 1 until publish)
        assertTrue(restore.indexOf("validateMetadata(") in 1 until publish)
        assertTrue(restore.indexOf("RecordingBackupPublication.publish(", publish) > publish)
        val publication = source("backup/RecordingBackupPublication.kt")
        assertTrue(publication.contains("Files.exists(it.toPath(), NOFOLLOW_LINKS)"))
        assertTrue(publication.contains("Files.move(stagedAudio.toPath(), file.toPath())"))
        assertFalse(publication.contains("StandardCopyOption"))
        assertTrue(restore.contains("created.asReversed().forEach(File::delete)"))
        assertTrue(restore.contains("copy.delete()"))
        assertTrue(restore.contains("job.ensureActive()"))
    }
}
