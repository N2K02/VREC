package com.vrec.app.experimental.adb

import android.content.Context
import android.os.Build
import com.vrec.app.experimental.daemon.ExperimentalCaptureDaemon
import dev.n2k02.adb.core.AdbCore
import dev.n2k02.adb.core.AdbPhase
import dev.n2k02.adb.core.AdbState
import dev.n2k02.adb.core.AdbTransportMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/** Pure legacy compatibility policy; all discovery/retry decisions live in ADB core. */
internal object WirelessPortRetryPolicy {
    fun freshPort(
        failedPort: Int, observedPort: Int?, attemptedPorts: Set<Int>,
        failure: AdbFailure?,
    ): Int? = observedPort?.takeIf {
        (failure == AdbFailure.CONNECTION_LOST || failure == AdbFailure.NETWORK_UNAVAILABLE) &&
            it in 1..65535 && it != failedPort && it !in attemptedPorts &&
            attemptedPorts.size < 3
    }
}

/**
 * VRec's existing Home/status callers observe the shared core. No independent
 * NSD listener, multicast lock, watchdog, recovery state machine or libadb
 * transport is constructed by this facade.
 */
object LocalWirelessAdb {
    enum class Phase { IDLE, SEARCHING, PAIRING, CONNECTING, SWITCHING, VERIFYING_TCP, READY, RECOVERY_REQUIRED }
    data class State(
        val phase: Phase = Phase.IDLE,
        val supported: Boolean = Build.VERSION.SDK_INT >= 30,
        val pairingPort: Int? = null,
        val connectPort: Int? = null,
        val scanning: Boolean = false,
        val pairing: Boolean = false,
        val message: String = "Checking Android Wireless debugging…",
        val paired: Boolean = false,
    )
    val status = MutableStateFlow(State())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var observing: Job? = null
    private var owning = false
    @Volatile private var observedCore: AdbCore? = null

    private fun snapshot(s: AdbState): State = State(
        phase = when (s.phase) {
            AdbPhase.IDLE, AdbPhase.STOPPED -> Phase.IDLE
            AdbPhase.SEARCHING -> Phase.SEARCHING
            AdbPhase.PAIRING -> Phase.PAIRING
            AdbPhase.CONNECTING -> Phase.CONNECTING
            AdbPhase.VERIFIED -> Phase.READY
            AdbPhase.NEEDS_SETUP -> Phase.RECOVERY_REQUIRED
        },
        pairingPort = s.pairingPort,
        connectPort = s.connectionPort,
        scanning = s.scanning,
        pairing = s.phase == AdbPhase.PAIRING,
        message = s.message,
        paired = s.connected || s.lastVerifiedAt > 0L,
    )

    @Synchronized fun start(context: Context, userInitiated: Boolean = false) {
        val app = context.applicationContext
        if (!canUseAdb(app)) return
        val adb = SharedAdbHostAdapter.core(app)
        if (observedCore !== adb) {
            observing?.cancel()
            observedCore = adb
            status.value = snapshot(adb.state.value)
            observing = scope.launch {
                // The core's final verified-shell hook completes recorder setup.
                // This flow is presentation only; a transient TLS badge is not enough.
                adb.state.collect { next -> status.value = snapshot(next) }
            }
        }
        if (!owning) {
            owning = true
            adb.acquireService()
        }
        if (userInitiated) scope.launch { if (canUseAdb(app) && observedCore === adb) adb.retry(auto = false) }
    }

    internal fun canUseAdb(context: Context): Boolean =
        ConnectionBackend.active == ConnectionBackend.ADB &&
            !ConnectionBackend.needsInitialChoice(context) && !AdbLifecycle.quitting &&
            !AdbUserChoices.manuallyStopped(context)

    /** Codes may come only from the user-enabled VRec Settings accessibility reader. */
    fun pair(context: Context, code: String, pairingPort: Int? = null) {
        val app = context.applicationContext
        if (!canUseAdb(app)) return
        start(app)
        val adb = observedCore ?: return
        val port = pairingPort?.takeIf { it in 1..65535 } ?: adb.state.value.pairingPort ?: return
        scope.launch {
            if (canUseAdb(app) && observedCore === adb) adb.pair(port, code)
        }
    }

    fun retry(context: Context) {
        if (ConnectionBackend.active != ConnectionBackend.ADB) return
        start(context, userInitiated = true)
    }

    fun retryAutomatically(context: Context) {
        val app = context.applicationContext
        if (!canUseAdb(app)) return
        start(app)
        val adb = observedCore ?: return
        scope.launch { if (canUseAdb(app) && observedCore === adb) adb.retry(auto = true) }
    }

    fun promoteVerifiedShellToTcp(context: Context) {
        val app = context.applicationContext
        if (!canUseAdb(app) ||
            com.vrec.app.calls.CallMonitor.hasLiveCall() ||
            com.vrec.app.recording.AdbFallbackNotice.enhancedActive.value) return
        scope.launch { if (canUseAdb(app)) SharedAdbHostAdapter.core(app).retry(auto = true) }
    }

    fun openSettings(context: Context) {
        start(context, userInitiated = true)
        observedCore?.beginAutomaticPairingDiscovery()
        AdbSelfRecovery.openWirelessDebugging(context)
    }

    @Synchronized fun stop(context: Context? = null) {
        if (owning) {
            owning = false
            observedCore?.releaseService()
        }
        observing?.cancel()
        observing = null
        observedCore = null
        status.value = State(message = "Automatic ADB discovery inactive")
    }

    fun shutdown(context: Context) = stop(context)
}

