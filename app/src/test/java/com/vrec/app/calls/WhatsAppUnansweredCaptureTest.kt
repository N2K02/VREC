package com.vrec.app.calls

import com.vrec.app.calls.WhatsAppUnansweredCapture.Import
import com.vrec.app.calls.WhatsAppUnansweredCapture.State
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsAppUnansweredCaptureTest {
    private val wa = "com.whatsapp"
    private val business = "com.whatsapp.w4b"
    private fun observe(
        tracker: WhatsAppUnansweredCapture, state: State, owner: String = wa, id: String = "one",
        outgoing: Boolean = true, connected: Boolean = false, exclusive: Boolean = true,
        created: Long = 1_000L, wall: Long = 1_050L,
    ) = tracker.observe(id, owner, created, outgoing, state, connected, exclusive, wall, wall)

    @Test fun onlyExactAuthenticatedPreAnswerSegmentCanBeDiscardedAfterExplicitCancellation() {
        for (pkg in listOf(wa, business)) {
            val t = WhatsAppUnansweredCapture()
            assertTrue(observe(t, State.PRE_ANSWER, owner = pkg))
            assertTrue(t.bind("one", "exact", pkg, 1_100L, 1_120L))
            assertEquals(Import.WAIT_FOR_TERMINAL, t.importDecision("exact", 1_130L))
            observe(t, State.DISCONNECTING, owner = pkg, wall = 1_200L)
            assertEquals(Import.WAIT_FOR_TERMINAL, t.importDecision("exact", 1_210L))
            observe(t, State.CANCELED, owner = pkg, wall = 1_220L)
            assertEquals(Import.DISCARD, t.importDecision("exact", 1_230L))
            assertEquals(Import.KEEP, t.importDecision("another segment", 1_230L))
        }
    }

    @Test fun preservesAnsweredGenericAndAmbiguousCalls() {
        for ((terminal, connected) in listOf(State.CANCELED to true, State.OTHER to false)) {
            val t = WhatsAppUnansweredCapture()
            observe(t, State.PRE_ANSWER)
            t.bind("one", "WhatsApp call", wa, 1_100L, 1_120L)
            observe(t, terminal, connected = connected, wall = 1_200L)
            assertEquals(Import.KEEP, t.importDecision("WhatsApp call", 1_210L))
        }
        val notificationOnly = WhatsAppUnansweredCapture()
        assertEquals(Import.KEEP, notificationOnly.importDecision("WhatsApp call", 1_210L))
    }

    @Test fun previousAnswerOrNonOutgoingDirectionCannotAuthorizeDiscard() {
        val t = WhatsAppUnansweredCapture()
        observe(t, State.PRE_ANSWER)
        t.bind("one", "exact", wa, 1_100L, 1_120L)
        observe(t, State.OTHER, connected = true, wall = 1_130L)
        observe(t, State.CANCELED, wall = 1_200L)
        assertEquals(Import.KEEP, t.importDecision("exact", 1_210L))

        val incoming = WhatsAppUnansweredCapture()
        assertFalse(observe(incoming, State.PRE_ANSWER, outgoing = false))
        assertFalse(incoming.bind("one", "exact", wa, 1_100L, 1_120L))
        observe(incoming, State.CANCELED, outgoing = false, wall = 1_200L)
        assertEquals(Import.KEEP, incoming.importDecision("exact", 1_210L))
    }

    @Test fun competitionAndServiceLossReleaseTheCaptureWithoutDiscard() {
        val t = WhatsAppUnansweredCapture()
        observe(t, State.PRE_ANSWER)
        t.bind("one", "exact", wa, 1_100L, 1_120L)
        observe(t, State.PRE_ANSWER, id = "parallel", exclusive = false, wall = 1_150L)
        observe(t, State.CANCELED, wall = 1_200L)
        assertEquals(Import.KEEP, t.importDecision("exact", 1_210L))

        val restarted = WhatsAppUnansweredCapture()
        observe(restarted, State.PRE_ANSWER, wall = 1_500L)
        assertFalse(restarted.bind("one", "preexisting file", wa, 1_100L, 1_600L))
        assertFalse(restarted.bind("one", "wrong package", business, 1_550L, 1_600L))
        assertTrue(restarted.bind("one", "new exact file", wa, 1_550L, 1_600L))
        restarted.dropObservations()
        observe(restarted, State.CANCELED, wall = 1_700L)
        assertEquals(Import.KEEP, restarted.importDecision("new exact file", 1_710L))
    }

    @Test fun terminalEvidenceAfterImportTimeoutCannotRetroactivelyDiscard() {
        val t = WhatsAppUnansweredCapture()
        observe(t, State.PRE_ANSWER)
        t.bind("one", "exact", wa, 1_100L, 1_120L)
        assertEquals(Import.WAIT_FOR_TERMINAL, t.importDecision("exact", 1_130L))
        t.forgetFile("exact")
        observe(t, State.CANCELED, wall = 3_000L)
        assertEquals(Import.KEEP, t.importDecision("exact", 3_010L))
    }

    @Test fun shellImportChecksBeforePublicationAndUsesExactAcknowledgedDelete() {
        val prefix = "app/src/main/java/com/vrec/app/"
        fun read(path: String) = listOf(File(prefix + path), File("../" + prefix + path))
            .first { it.isFile }.readText()
        val daemon = read("experimental/daemon/ExperimentalCaptureDaemon.kt")
        val loop = daemon.substringAfter("for (name in waiting)").substringBefore("private suspend fun shouldSkipUnansweredWhatsApp")
        assertTrue(loop.indexOf("shouldSkipUnansweredWhatsApp(name)") in 1 until loop.indexOf("RecordingStore.publishShellImport"))
        assertTrue(loop.contains("delete(context, name)\n                        whatsappUnansweredCapture.forgetFile(name)"))
        assertTrue(loop.contains("!preferred.exists() && WhatsAppUnansweredCapture.isWhatsApp(identity.appPackage)"))
        val service = read("calls/VrecInCallService.kt")
        assertTrue(service.contains("details.disconnectCause?.code == DisconnectCause.CANCELED"))
        assertTrue(service.contains("ExperimentalCaptureDaemon.captureSnapshot(app)"))
        assertFalse(service.contains("VoipNotifListener"))
        assertTrue(read("calls/CallMonitor.kt").contains("session.shellObservedAt ?: session.connectedAt ?: return"))
    }
}
