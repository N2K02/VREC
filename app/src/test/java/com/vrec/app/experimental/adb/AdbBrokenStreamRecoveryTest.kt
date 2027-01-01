package com.vrec.app.experimental.adb

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** The shared library, not VREC, owns native streams and deadline teardown. */
class AdbBrokenStreamRecoveryTest {
    private fun transportSource(): String = listOf(
        File("app/src/main/java/com/vrec/app/experimental/adb/AdbTransport.kt"),
        File("../app/src/main/java/com/vrec/app/experimental/adb/AdbTransport.kt"),
    ).first { it.isFile }.readText()

    @Test fun commandsAreAlwaysExecutedByVerifiedCore() {
        val src = transportSource()
        assertTrue(src.contains("existing().execVerified(command, timeoutMs)"))
        assertFalse(src.contains("openStream("))
        assertFalse(src.contains("readLine()"))
    }

    @Test fun failuresPreserveCancellationAndRetireOnlySharedSession() {
        val src = transportSource()
        assertTrue(src.contains("catch (cancelled: CancellationException)"))
        assertTrue(src.contains("throw cancelled"))
        assertTrue(src.contains("SharedAdbHostAdapter.current()?.disconnectIdle()"))
        assertFalse(src.contains("AbsAdbConnectionManager"))
    }

    @Test fun noIndependentWatchdogCanCloseNewerCoreConnection() {
        val src = transportSource()
        assertFalse(src.contains("val watchdog ="))
        assertFalse(src.contains("manager = null"))
        assertFalse(src.contains("mutex.withLock"))
        assertTrue(src.contains("val isConnected: Boolean"))
    }

    @Test fun largeRecordingsUseAuthenticatedSocketNotBoundedShellText() {
        val daemon = listOf(
            File("app/src/main/java/com/vrec/app/experimental/daemon/ExperimentalCaptureDaemon.kt"),
            File("../app/src/main/java/com/vrec/app/experimental/daemon/ExperimentalCaptureDaemon.kt"),
        ).first { it.isFile }.readText()
        val transfer = daemon.substringAfter("open(context, 'f', nameBytes(name)).use { sock ->")
            .substringBefore("val integrityStart =")
        assertTrue(daemon.contains("MessageDigest.isEqual(signature, mac(key, \"vrec-daemon\", nonceA, nonceB))"))
        assertTrue(transfer.contains("AudioStream(sock, verified = true)"))
        assertTrue(transfer.contains("stream.readPacket()"))
        assertTrue(transfer.contains("muxer.write(packet.data, packet.pts)"))
        assertTrue(transfer.contains("output.fd.sync()"))
        assertFalse(transfer.contains("AdbTransport.exec("))
        assertFalse(transfer.contains("runShell("))
        assertTrue(daemon.contains("NativeOggVerifier.requireComplete(temp, packets)"))
    }

    @Test fun quitRetiresHostCoreBeforeInterruptingItsShell() {
        val adapter = listOf(
            File("app/src/main/java/com/vrec/app/experimental/adb/SharedAdbHostAdapter.kt"),
            File("../app/src/main/java/com/vrec/app/experimental/adb/SharedAdbHostAdapter.kt"),
        ).first { it.isFile }.readText()
        val shutdown = adapter.substringAfter("suspend fun shutdown()").substringBefore("fun create(")
        val detach = shutdown.indexOf("active.value = null")
        val uninstall = shutdown.indexOf("AdbCoreRegistry.uninstall(it)")
        val quit = shutdown.indexOf("it.quit()")
        assertTrue(detach >= 0 && detach < uninstall && uninstall < quit)
        assertTrue(transportSource().contains("SharedAdbHostAdapter.current()?.disconnectIdle()"))
        assertFalse(transportSource().contains(".quit()"))
    }

    @Test fun verifiedSharedLibraryUpgradeKeepsAdbRecoveryBuildable() {
        val build = listOf(File("app/build.gradle.kts"), File("../app/build.gradle.kts"))
            .first { it.isFile }.readText()
        assertTrue(build.contains("val themeVersion = \"0.1.0-exp-8e62557f2b5e\""))
        assertTrue(build.contains("strictly(themeVersion)"))
        assertTrue(build.contains("75527b5f2e38dcea91fc9bb488ff1ae804a4cbf4864c128f920ca1780a99060f"))
        assertTrue(build.contains("dependsOn(verifyDashboardThemeArtifact)"))
        assertTrue(build.contains("dev.n2k02:updater:0.1.0-exp-80a6fbed752f"))
        assertTrue(build.contains("\"updater\" to \"0.1.0-exp-80a6fbed752f\""))
        assertTrue(build.contains("04d7b9a984d327cf83e65a51c2598720efcfa4bae8dd1a4099fff578cde06fdc"))
        assertTrue(build.contains("dependsOn(verifyExperimentalUpdaterArtifact)"))
        assertTrue(build.contains("libn2k02_updater_metadata.so"))
        assertTrue(build.contains("dev.n2k02:networkcore:0.1.0-exp-0da0bf8b156e"))
        assertTrue(build.contains("274d5549e4918b3be87618b368bcd51a68c9b189e5e4a87ead7b5eaf1c52bcb7"))
        assertTrue(build.contains("dependsOn(verifyNetworkCoreArtifact)"))
        assertTrue(build.contains("dev.n2k02:adb-core:0.1.0-exp-9caa17b8470c"))
        assertTrue(build.contains("278275a8e5525a84398c7fbde8a5e169d9b14776c8625bd67725bb6d37c137c1"))
        assertTrue(build.contains("dependsOn(verifyAdbCoreArtifact)"))
        assertTrue(build.contains("\"adb-core\" to \"0.1.0-exp-9caa17b8470c\""))
        assertTrue(build.contains("""listOf("debugCompileClasspath", "debugRuntimeClasspath", "releaseCompileClasspath", "releaseRuntimeClasspath")"""))
        assertTrue(build.contains("sharedPins.forEach"))
        assertTrue(build.contains("check(versions == listOf(pin))"))
    }
}
