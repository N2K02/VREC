package com.vrec.app.recording

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class NativeRecordingInventoryContractTest {
    private fun src(path: String) = listOf(File(path), File("../$path")).first { it.isFile }.readText()

    private fun row(time: Long, favorite: Boolean, duration: Long, bytes: Long) = Recording(
        file = File("synthetic.ogg"), startedAt = time, direction = CallDirection.UNKNOWN,
        peer = null, sourceLabel = null, silent = false, favorite = favorite,
        durationMs = duration, sizeBytes = bytes, modifiedAt = 0L,
    )

    @Test fun actualWrapperAndManagedFallbackHaveExactSummaryAndRetentionParity() {
        val rng = java.util.Random(2027)
        val expectNative = System.getProperty("vrec.test.native.inventory") == "true"
        repeat(100) {
            val records = List(64) { index ->
                row(rng.nextLong(), rng.nextBoolean(),
                    if (index % 3 == 0) Long.MAX_VALUE else rng.nextLong(),
                    if (index % 4 == 0) Long.MIN_VALUE else rng.nextLong())
            }
            val managed = RecordingLibraryStats.from(records, preferNative = false)
            assertEquals(managed, RecordingLibraryStats.from(records))
            if (expectNative) assertEquals(managed, NativeRecordingInventory.summarize(records))
            for (days in listOf(30, 90, 180, 365)) {
                val now = 500L * RecordingRetentionPolicy.DAY_MS
                val expected = records.indices.filter {
                    val r = records[it]
                    RecordingRetentionPolicy.savedEligible(r.startedAt, r.favorite, days, now)
                }.toIntArray()
                val actual = NativeRecordingInventory.retentionCandidates(records, days, now)
                if (expectNative) assertNotNull(actual)
                if (actual != null) assertArrayEquals(expected, actual)
            }
        }
    }

    @Test fun disabledAndOversizedInputUseManagedCompleteFallback() {
        val records = List(NativeRecordingInventory.MAX_ROWS + 1) { row(1, false, 1, 1) }
        assertNull(NativeRecordingInventory.summarize(records))
        assertNull(NativeRecordingInventory.retentionCandidates(records, 30, Long.MAX_VALUE))
        assertNull(NativeRecordingInventory.retentionCandidates(records.take(1), 0, Long.MAX_VALUE))
        val stats = RecordingLibraryStats.from(records)
        assertEquals(records.size, stats.count)
        assertEquals(records.size.toLong(), stats.audioBytes)
        assertEquals(records.size.toLong(), stats.durationMs)
    }

    @Test fun onlyManagedPolicyAndFreshFileIdentityAuthorizeRetention() {
        val source = src("app/src/main/java/com/vrec/app/recording/Recordings.kt")
        val cleanup = source.substringAfter("fun cleanOldSaved(").substringBefore("internal fun trashDir")
        val enabled = cleanup.indexOf("if (days == 0) return 0")
        val candidate = cleanup.indexOf("NativeRecordingInventory.retentionCandidates")
        val initial = cleanup.indexOf("RecordingRetentionPolicy.savedEligible(item.startedAt, item.favorite")
        val lock = cleanup.indexOf("synchronized(metadataLock)")
        val identity = cleanup.indexOf("matchesAudioSnapshot(item)")
        val fresh = cleanup.indexOf("val current = read(item.file)")
        val managed = cleanup.indexOf("RecordingRetentionPolicy.savedEligible(current.startedAt, current.favorite")
        val move = cleanup.indexOf("moveToTrash(context, current)")
        assertTrue(enabled >= 0 && enabled < candidate && candidate < initial && initial < lock &&
            lock < identity && identity < fresh && fresh < managed && managed < move)
        assertTrue(cleanup.contains("nativeCandidates?.asSequence() ?: snapshot.indices.asSequence()"))
        assertFalse(cleanup.contains(".delete("))
        val wrapper = src("app/src/main/java/com/vrec/app/recording/NativeRecordingInventory.kt")
        assertTrue(wrapper.contains("row.startedAt"))
        assertTrue(wrapper.contains("row.favorite"))
        assertFalse(wrapper.contains("row.file"))
        assertFalse(wrapper.contains("row.peer"))
        assertFalse(wrapper.contains("row.phoneNumber"))
        assertFalse(wrapper.contains("row.contactName"))
        assertFalse(wrapper.contains("row.notes"))
    }
}
