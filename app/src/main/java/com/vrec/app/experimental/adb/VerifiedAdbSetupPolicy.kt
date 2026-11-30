package com.vrec.app.experimental.adb

import java.util.concurrent.atomic.AtomicLong

/** First verified setup is independent of recording being on; recovery stays opt-in. */
internal object VerifiedAdbSetupPolicy {
    fun permits(
        backendConfirmed: Boolean,
        adbSelected: Boolean,
        stopped: Boolean,
        setupBusy: Boolean,
        recoveryDisabled: Boolean,
        previouslyAuthorized: Boolean,
        recordingEnabled: Boolean,
        explicitSetup: Boolean,
    ): Boolean = backendConfirmed && adbSelected && !stopped && !setupBusy &&
        (explicitSetup || (!recoveryDisabled && (!previouslyAuthorized || recordingEnabled)))
}

/** A pending explicit Retry/pairing may finish when mDNS resolves the port later. */
internal class AdbExplicitSetupWindow {
    private val deadlineMs = AtomicLong(0)

    fun open(nowMs: Long) { deadlineMs.set(nowMs + 120_000L) }
    fun clear() { deadlineMs.set(0) }

    fun consume(nowMs: Long): Boolean = deadlineMs.getAndSet(0) > nowMs
}
