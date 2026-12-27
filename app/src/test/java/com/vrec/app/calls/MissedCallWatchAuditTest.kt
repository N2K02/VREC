package com.vrec.app.calls

import org.junit.Assert.*
import org.junit.Test

class MissedCallWatchAuditTest {
    @Test fun detectedCallDoesNotTriggerWarning() {
        assertFalse(MissedCallWatchAudit.missedSince(10000, 20000, listOf(19000)))
    }
    @Test fun missedRecentCallTriggersWarning() {
        assertTrue(MissedCallWatchAudit.missedSince(10000, 15000, listOf(20000)))
    }
    @Test fun ignoresCallBeforeWatchStarted() {
        assertFalse(MissedCallWatchAudit.missedSince(10000, 0, listOf(9000)))
    }
    @Test fun noBaselineMeansInconclusiveNotFailure() {
        assertFalse(MissedCallWatchAudit.missedSince(0, 0, listOf(4000)))
    }
    @Test fun laterObservedCallDoesNotClaimEarlierGapWasCovered() {
        assertTrue(MissedCallWatchAudit.missedSince(10_000, 0, listOf(20_000)))
        val sampled = MissedCallWatchAudit.missedSince(10_000, 42_000, listOf(20_000, 40_000))
        assertFalse(sampled)
        assertTrue(MissedCallWatchAudit.coverageDescription(sampled).contains("earlier coverage is unknown"))
    }

    @Test fun unavailableOrTruncatedHistoryIsNotReportedAsCovered() {
        assertEquals("Call log coverage not checked", MissedCallWatchAudit.coverageDescription(null))
    }
}
