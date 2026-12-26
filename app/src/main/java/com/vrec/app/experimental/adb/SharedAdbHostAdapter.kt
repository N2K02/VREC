package com.vrec.app.experimental.adb

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import dev.n2k02.adb.core.AdbCore
import dev.n2k02.adb.core.AdbCoreRegistry
import dev.n2k02.adb.core.AdbHostHooks
import dev.n2k02.adb.core.AdbIdentity as CoreIdentity
import dev.n2k02.adb.core.AdbIdentitySource
import dev.n2k02.adb.core.AdbOption
import dev.n2k02.adb.core.AdbPreferenceStore
import dev.n2k02.adb.core.LibAdbWire
import dev.n2k02.adb.core.LocalAdbDiscovery

/**
 * Migration adapter. Preserves VRec's authorization files and boot-scoped choices.
 * Do not initialize a second live ADB connection alongside the legacy engine.
 * The calling service must retire legacy transport before adopting this instance.
 */
internal object SharedAdbHostAdapter {
    private val active = MutableStateFlow<AdbCore?>(null)
    val session = active.asStateFlow()

    fun core(context: Context): AdbCore {
        check(ConnectionBackend.active == ConnectionBackend.ADB &&
            !ConnectionBackend.needsInitialChoice(context)) {
            "ADB is not the confirmed active connection backend"
        }
        return active.value ?: synchronized(this) {
            active.value ?: create(context.applicationContext).also {
                active.value = it
                AdbCoreRegistry.install(it)
            }
        }
    }

    fun current(): AdbCore? = active.value

    suspend fun shutdown() {
        val old = synchronized(this) { active.value.also { active.value = null } }
        ConnectionResilience.clearPairingObservation()
        old?.let { AdbCoreRegistry.uninstall(it); it.quit() }
    }

    fun create(context: Context): AdbCore {
        val app = context.applicationContext
        val identity = AdbIdentitySource { ctx ->
            val existing = AdbIdentity.getOrCreate(ctx)
            CoreIdentity(existing.privateKey, existing.certificate)
        }
        val setupWindow = AdbExplicitSetupWindow()
        return AdbCore(
            LibAdbWire(app, identity, "VREC"), Choices(app, setupWindow), LocalAdbDiscovery(app),
            object : AdbHostHooks {
                override suspend fun onVerifiedShell() {
                    // The core emits this only for the final live shell, after
                    // any TLS -> TCP promotion. A pairing code alone is not enough.
                    val verifiedCore = current() ?: return
                    AdbLifecycle.coordinateSetup {
                        if (current() === verifiedCore)
                            ExperimentalRecording.finishVerifiedAdbSetup(
                                app, explicitSetup = setupWindow.consume(SystemClock.elapsedRealtime()),
                            )
                    }
                    ConnectionResilience.onVerifiedShell(app, verifiedCore)
                }

                override suspend fun onRestoreAfterRestartChanged(enabled: Boolean) {
                    if (enabled) AdbSelfRecovery.grantSecureSettings(app)
                    else AdbSelfRecovery.revokeSecureSettings(app)
                }
            },
        )
    }

    private class Choices(
        private val app: Context,
        private val setupWindow: AdbExplicitSetupWindow,
    ) : AdbPreferenceStore {
        private val timestamps = app.getSharedPreferences("vrec_adb_user_choices", Context.MODE_PRIVATE)
        override fun enabled(option: AdbOption) = when (option) {
            AdbOption.AUTO_PAIR -> AdbUserChoices.autoPairCode(app)
            AdbOption.WATCHDOG -> AdbUserChoices.connectionWatchdog(app)
            AdbOption.START_ON_BOOT -> AdbUserChoices.startOnBoot(app)
            AdbOption.RESTORE_AFTER_RESTART -> AdbUserChoices.restoreAfterRestart(app)
            AdbOption.TCP_5555 -> AdbUserChoices.tcpMode(app)
        }
        override fun setEnabled(option: AdbOption, enabled: Boolean) {
            when (option) {
                AdbOption.AUTO_PAIR -> AdbUserChoices.setAutoPairCode(app, enabled)
                AdbOption.WATCHDOG -> AdbLifecycle.configureWatchdog(app, enabled)
                AdbOption.START_ON_BOOT -> {
                    AdbUserChoices.setStartOnBoot(app, enabled)
                    AdbLifecycle.configureWatchdog(app, AdbUserChoices.connectionWatchdog(app))
                }
                AdbOption.RESTORE_AFTER_RESTART -> AdbUserChoices.setRestoreAfterRestart(app, enabled)
                AdbOption.TCP_5555 -> AdbUserChoices.setTcpMode(app, enabled)
            }
        }
        override fun manuallyStopped() = AdbUserChoices.manuallyStopped(app)
        override fun setManuallyStopped(stopped: Boolean) {
            // In adb-core, only an explicit Retry or a user-started pairing
            // reaches this method with false. Automated retries stay automatic.
            if (stopped) setupWindow.clear()
            else setupWindow.open(SystemClock.elapsedRealtime())
            AdbUserChoices.setManuallyStopped(app, stopped)
        }
        override fun lastTlsPort() = AdbUserChoices.lastVerifiedPort(app)
        override fun setLastTlsPort(port: Int) = AdbUserChoices.rememberVerifiedPort(app, port)
        override fun lastVerifiedAt() = timestamps.getLong("core_verified_at", 0L)
        override fun setLastVerifiedAt(timeMs: Long) {
            timestamps.edit().putLong("core_verified_at", timeMs).apply()
        }
        override fun wasAuthorized() = AdbUserChoices.lastVerifiedWirelessBoot(app) >= 0
        override fun setAuthorized() = AdbUserChoices.rememberVerifiedWirelessBoot(app)
    }
}
