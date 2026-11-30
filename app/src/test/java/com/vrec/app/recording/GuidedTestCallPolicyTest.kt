package com.vrec.app.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuidedTestCallPolicyTest {
    private fun item(path: String, at: Long, cellular: Boolean = true) =
        GuidedTestCallPolicy.Candidate(path, at, cellular)

    @Test fun neverUsesOlderUnfinishedOrNonCellularRecordings() {
        val result = GuidedTestCallPolicy.match(500L, 800L, listOf(
            item("older", 499L), item("future", 801L), item("other", 601L, false), item("exact", 696L),
        ))
        assertEquals(GuidedTestCallPolicy.Match.One("exact"), result)
    }

    @Test fun multipleCallsNeverPickLatestOrFirst() {
        assertEquals(GuidedTestCallPolicy.Match.Ambiguous, GuidedTestCallPolicy.match(
            500L, 800L, listOf(item("one", 601L), item("two", 700L)),
        ))
    }

    @Test fun aFiveMinuteCallStartWindowDoesNotRejectLaterImportOfThatCall() {
        val start = 500L
        val expiry = start + GuidedTestCallPolicy.WINDOW_MS
        assertTrue(GuidedTestCallPolicy.withinWindow(start, expiry))
        assertFalse(GuidedTestCallPolicy.withinWindow(start, expiry + 1L))
        assertFalse(GuidedTestCallPolicy.withinWindow(start, start - 1L))
        assertEquals(GuidedTestCallPolicy.Match.One("in window"), GuidedTestCallPolicy.match(
            start, expiry + 50L, listOf(item("too late", expiry + 1L), item("in window", expiry)),
        ))
        assertEquals(GuidedTestCallPolicy.Match.None, GuidedTestCallPolicy.match(0L, 800L, listOf(item("call", 601L))))
        assertEquals(GuidedTestCallPolicy.Match.None, GuidedTestCallPolicy.match(start, 499L, listOf(item("call", 601L))))
    }
    @Test fun aSavedFileIsNotReportedAsAudibleWithoutDecodedSamples() {
        fun audio(silent: Boolean, samples: Boolean, warning: Boolean) =
            GuidedTestCallPolicy.audioStatus(silent, samples, warning)
        assertEquals(GuidedTestCallPolicy.Audio.SILENT_FLAG, audio(true, true, true))
        assertEquals(GuidedTestCallPolicy.Audio.NOT_CONFIRMED, audio(false, false, false))
        assertEquals(GuidedTestCallPolicy.Audio.WARNING, audio(false, true, true))
        assertEquals(GuidedTestCallPolicy.Audio.DECODED, audio(false, true, false))
    }
}
