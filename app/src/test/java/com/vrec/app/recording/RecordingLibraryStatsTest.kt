package com.vrec.app.recording

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingLibraryStatsTest {
    private fun recording(duration: Long, bytes: Long) = Recording(
        file = File("fixture.ogg"),
        startedAt = 0L,
        direction = CallDirection.UNKNOWN,
        peer = null,
        sourceLabel = null,
        silent = false,
        durationMs = duration,
        sizeBytes = bytes,
        modifiedAt = 0L,
    )

    @Test fun emptyLibraryHasZeroTotals() {
        val stats = RecordingLibraryStats.from(emptyList())
        assertEquals(0, stats.count)
        assertEquals(0L, stats.durationMs)
        assertEquals(0L, stats.audioBytes)
        assertEquals("0s", stats.durationLabel())
        assertFalse(stats.hasUnknownDuration)
    }

    @Test fun totalsUseSavedMetadataAndAudioSizes() {
        val stats = RecordingLibraryStats.from(listOf(recording(3_600_000L, 1024), recording(61_999L, 2048)))
        assertEquals(2, stats.count)
        assertEquals(3_661_999L, stats.durationMs)
        assertEquals(3072L, stats.audioBytes)
        assertEquals("1h 1m 1s", stats.durationLabel())
        assertFalse(stats.hasUnknownDuration)
    }

    @Test fun missingDurationDoesNotSubtractFromKnownTime() {
        val stats = RecordingLibraryStats.from(listOf(recording(65_000, 2048), recording(0, 512), recording(-1, -1)))
        assertEquals(3, stats.count)
        assertEquals(65_000L, stats.durationMs)
        assertEquals(2560L, stats.audioBytes)
        assertEquals("1m 5s", stats.durationLabel())
        assertTrue(stats.hasUnknownDuration)
    }

    @Test fun oversizedNumericTotalsSaturateInsteadOfWrappingNegative() {
        val recordings = listOf(recording(Long.MAX_VALUE, Long.MAX_VALUE),
            recording(3000L, 1200L), recording(Long.MIN_VALUE, Long.MIN_VALUE))
        val stats = RecordingLibraryStats.from(recordings, preferNative = false)
        assertEquals(Long.MAX_VALUE, stats.durationMs)
        assertEquals(Long.MAX_VALUE, stats.audioBytes)
        assertTrue(stats.hasUnknownDuration)
        assertEquals(stats, RecordingLibraryStats.from(recordings))
    }

    @Test fun shortDurationUsesSeconds() {
        assertEquals("17s", RecordingLibraryStats.from(listOf(recording(17_900, 10))).durationLabel())
    }
}
