package com.vrec.app.calls

import android.os.Build
import android.os.SystemClock
import android.telecom.DisconnectCause
import com.vrec.app.experimental.daemon.ExperimentalCaptureDaemon
import com.vrec.app.experimental.daemon.ShellRecordingIdentity
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import android.telecom.Call
import android.telecom.InCallService
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import androidx.annotation.RequiresApi
import com.vrec.app.Log
import com.vrec.app.Prefs
import com.vrec.app.recording.CallDirection
import java.util.IdentityHashMap

/**
 * Non-UI Telecom observer. Requires an allowed android:manage_ongoing_calls AppOp on Android 12+.
 * It does NOT replace the dialer, handle call controls, or capture call audio.
 */
@RequiresApi(Build.VERSION_CODES.S)
class VrecInCallService : InCallService() {
    private val ids = IdentityHashMap<Call, String>()
    private val listeners = IdentityHashMap<Call, Call.Callback>()
    private var serial = 0L
    private val callScope = MainScope()
    private val snapshotJobs = mutableMapOf<String, Job>()
    // Once a call may have connected or become ambiguous, never restart its candidacy.
    private val ineligible = mutableSetOf<String>()

    override fun onCreate() {
        super.onCreate()
        CallMonitor.onTelecomBound(true)
        Log.i("Telecom non-UI service connected")
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        if (!Prefs.experimentalCallDetection(this)) return
        val id = "telecom-" + (++serial)
        ids[call] = id
        if (ids.size != 1) {
            ineligible.addAll(ids.values)
            whatsappUnansweredCapture.dropObservations()
        }
        val callback = object : Call.Callback() {
            override fun onStateChanged(call: Call, state: Int) = publish(call)
            override fun onDetailsChanged(call: Call, details: Call.Details) = publish(call)
            override fun onChildrenChanged(call: Call, children: MutableList<Call>) = publish(call)
        }
        listeners[call] = callback
        call.registerCallback(callback)
        publish(call)
    }

    private fun publish(call: Call) {
        val id = ids[call] ?: return
        val details = runCatching { call.details }.getOrNull() ?: return
        val account = details.accountHandle
        val owner = account?.componentName?.packageName
        val telecom = getSystemService(TelecomManager::class.java)
        val cellular = owner == null || owner == "com.android.phone" ||
            owner == telecom?.defaultDialerPackage || owner == telecom?.systemDialerPackage
        val selfManaged = details.hasProperty(Call.Details.PROPERTY_SELF_MANAGED)
        val flow = when (details.callDirection) {
            Call.Details.DIRECTION_INCOMING -> CallDirection.INCOMING
            Call.Details.DIRECTION_OUTGOING -> CallDirection.OUTGOING
            else -> CallDirection.UNKNOWN
        }
        val state = details.state
        observeUnansweredCapture(call, id, owner, flow, details)
        val number = details.handle?.takeIf {
            it.scheme.equals("tel", true) && details.handlePresentation == TelecomManager.PRESENTATION_ALLOWED
        }?.schemeSpecificPart
        val voip = !cellular || selfManaged
        val appName = if (voip) CallMetadataResolver.cleanAppName(details.callerDisplayName) else null
        val participantNumbers = if (voip) VoipIdentityPolicy.numbers(
            listOfNotNull(number) + call.children.mapNotNull { child ->
                child.details.handle?.takeIf {
                    it.scheme.equals("tel", true) && child.details.handlePresentation == TelecomManager.PRESENTATION_ALLOWED
                }?.schemeSpecificPart
            }) else emptyList()
        val name = CallerPresentationPolicy.resolvedName(
            isCellular = cellular && !selfManaged,
            restrictedPresentation =
                details.handlePresentation == TelecomManager.PRESENTATION_RESTRICTED,
            name = appName ?: CallMetadataResolver.cleanName(details.contactDisplayName)
                ?: CallMetadataResolver.cleanName(details.callerDisplayName)
                ?: if (CallMetadataResolver.privateCallerLabel(details.contactDisplayName) ||
                    CallMetadataResolver.privateCallerLabel(details.callerDisplayName)) "Private number" else null,
            number = number,
        )
        CallMonitor.onTelecomEvent(
            this, id, state, owner, !cellular || selfManaged,
            flow, number, name, account?.id, details.connectTimeMillis.takeIf { it > 0L },
            videoCall = VideoProfile.isVideo(details.videoState),
            originalCallerName = appName, phoneNumbers = participantNumbers,
        )
    }

    private fun observeUnansweredCapture(
        call: Call, id: String, owner: String?, flow: CallDirection, details: Call.Details,
    ) {
        val state = details.state
        val exclusive = ids.size == 1 && ids[call] == id
        val outgoingWhatsApp = WhatsAppUnansweredCapture.isWhatsApp(owner) &&
            flow == CallDirection.OUTGOING
        val connected = details.connectTimeMillis > 0L ||
            state == Call.STATE_ACTIVE || state == Call.STATE_HOLDING
        val phase = when (state) {
            Call.STATE_DIALING, Call.STATE_CONNECTING -> WhatsAppUnansweredCapture.State.PRE_ANSWER
            Call.STATE_DISCONNECTING -> WhatsAppUnansweredCapture.State.DISCONNECTING
            Call.STATE_DISCONNECTED -> if (details.disconnectCause?.code == DisconnectCause.CANCELED)
                WhatsAppUnansweredCapture.State.CANCELED else WhatsAppUnansweredCapture.State.OTHER
            else -> WhatsAppUnansweredCapture.State.OTHER
        }
        if (outgoingWhatsApp && state == Call.STATE_DISCONNECTED) {
            Log.i("Outgoing WhatsApp ended: explicitCancellation=${phase == WhatsAppUnansweredCapture.State.CANCELED}" +
                " connectionObserved=$connected")
        }
        if (connected || !exclusive || state == Call.STATE_RINGING ||
            (state == Call.STATE_DISCONNECTED && phase != WhatsAppUnansweredCapture.State.CANCELED)) {
            ineligible.add(id)
        }
        if (id in ineligible || !outgoingWhatsApp ||
            !Prefs.recordingEnabled(this) || !Prefs.recordVoip(this)) {
            whatsappUnansweredCapture.forgetObservation(id)
            snapshotJobs.remove(id)?.cancel()
            return
        }
        val needsSnapshot = whatsappUnansweredCapture.observe(
            id, owner, details.creationTimeMillis, true, phase, connected, exclusive,
            System.currentTimeMillis(), SystemClock.elapsedRealtime(),
        )
        if (phase != WhatsAppUnansweredCapture.State.PRE_ANSWER) {
            snapshotJobs.remove(id)?.cancel()
        } else if (needsSnapshot && snapshotJobs[id]?.isActive != true) {
            val app = applicationContext
            snapshotJobs[id] = callScope.launch {
                fun stillDialing(): Boolean {
                    val current = call.details ?: return false
                    return ids[call] == id && ids.size == 1 && id !in ineligible &&
                        current.connectTimeMillis <= 0L &&
                        current.accountHandle?.componentName?.packageName == owner &&
                        current.callDirection == Call.Details.DIRECTION_OUTGOING &&
                        (current.state == Call.STATE_DIALING || current.state == Call.STATE_CONNECTING)
                }
                repeat(120) {
                    if (!stillDialing() || !ExperimentalCaptureDaemon.ready.value) return@launch
                    val result = ExperimentalCaptureDaemon.captureSnapshot(app)
                    if (!stillDialing()) return@launch
                    if (result is ExperimentalCaptureDaemon.CaptureSnapshot.Recording) {
                        val identity = ShellRecordingIdentity.fromName(result.file)
                        if (identity != null && whatsappUnansweredCapture.bind(
                                id, result.file, identity.appPackage, identity.startedAt, System.currentTimeMillis(),
                            )) return@launch
                    }
                    delay(500L)
                }
            }
        }
    }

    override fun onCallRemoved(call: Call) {
        // The last Call.Details can hold the only explicit final disconnect cause.
        if (call.details?.state == Call.STATE_DISCONNECTED) publish(call)
        val id = ids.remove(call)
        listeners.remove(call)?.let { call.unregisterCallback(it) }
        if (id != null) {
            snapshotJobs.remove(id)?.cancel()
            whatsappUnansweredCapture.forgetObservation(id)
            ineligible.remove(id)
            CallMonitor.onTelecomRemoved(this, id)
        }
        super.onCallRemoved(call)
    }

    override fun onDestroy() {
        callScope.cancel()
        whatsappUnansweredCapture.dropObservations()
        listeners.forEach { (call, listener) -> runCatching { call.unregisterCallback(listener) } }
        ids.keys.toList().forEach { call -> ids[call]?.let { CallMonitor.onTelecomRemoved(this, it) } }
        ids.clear()
        listeners.clear()
        CallMonitor.onTelecomBound(false)
        super.onDestroy()
    }
}
