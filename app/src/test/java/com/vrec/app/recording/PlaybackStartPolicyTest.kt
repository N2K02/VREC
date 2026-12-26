package com.vrec.app.recording

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackStartPolicyTest {
    @Test fun waitsForPreparationAndFocusBeforePlaying() {
        val state = PlaybackStartPolicy()
        state.load()
        assertFalse(state.canStart)
        assertFalse(state.focusResult(true))
        state.prepared()
        assertTrue(state.canStart)
        assertFalse(state.playing)
        assertTrue(state.focusResult(true))
        assertTrue(state.playing)
    }

    @Test fun focusDenialStaysPausedUntilExplicitRetry() {
        val state = PlaybackStartPolicy()
        state.load()
        state.prepared()
        assertFalse(state.focusResult(false))
        assertFalse(state.wantsPlayback)
        assertFalse(state.focusResult(true))
        state.requestPlayback()
        assertTrue(state.focusResult(true))
    }

    @Test fun noisyRouteDuringPreparationCancelsPendingAutoplay() {
        val state = PlaybackStartPolicy()
        state.load()
        state.pause()
        state.prepared()
        assertFalse(state.canStart)
        assertFalse(state.focusResult(true))
        state.requestPlayback()
        assertTrue(state.focusResult(true))
    }

    @Test fun noisyRouteAfterStartPausesWithoutResumingWhenFocusReturns() {
        val state = PlaybackStartPolicy()
        state.load()
        state.prepared()
        assertTrue(state.focusResult(true))
        state.pause()
        assertFalse(state.playing)
        assertFalse(state.canStart)
        assertFalse(state.focusResult(true))
    }

    @Test fun replacingOrStoppingRecordingDropsOldReadiness() {
        val state = PlaybackStartPolicy()
        state.load()
        state.prepared()
        assertTrue(state.focusResult(true))
        state.load()
        assertFalse(state.playing)
        assertFalse(state.canStart)
        state.stop()
        state.prepared()
        assertFalse(state.canStart)
    }
}
