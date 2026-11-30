package com.vrec.app.experimental.daemon

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecorderStartShutdownGateTest {
    @Test fun closingGateRejectsQueuedStartsAndWaitsForCurrentStart() = runBlocking {
        val lock = Mutex()
        val gate = RecorderStartShutdownGate(lock)
        val finishFirstStart = CompletableDeferred<Unit>()
        val running = async(start = CoroutineStart.UNDISPATCHED) {
            lock.withLock { finishFirstStart.await() }
        }
        val queued = async(start = CoroutineStart.UNDISPATCHED) {
            lock.withLock { !gate.paused }
        }
        val pause = async(start = CoroutineStart.UNDISPATCHED) { gate.pauseAndDrain() }

        assertTrue(gate.paused)
        assertFalse(pause.isCompleted)
        finishFirstStart.complete(Unit)
        running.await()
        pause.await()
        assertFalse(queued.await())
        assertTrue(lock.withLock { gate.paused }) // Draining did not retain the lock.

        gate.resume()
        assertTrue(lock.withLock { !gate.paused })
    }
}
