package com.vrec.app.experimental.daemon

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Blocks new helper launches/configuration during safe Quit. Share the mutex
 * used by the single helper-start entry point; never hold it across shutdown.
 */
internal class RecorderStartShutdownGate(private val helperLock: Mutex) {
    @Volatile var paused = false
        private set

    suspend fun pauseAndDrain() {
        // Stop queued starts before waiting, then let any in-flight start finish.
        paused = true
        helperLock.withLock { }
    }

    fun resume() { paused = false }
}
