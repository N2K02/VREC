package com.vrec.app.calls

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telecom.Call
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import com.vrec.app.experimental.daemon.ExperimentalCaptureDaemon
import com.vrec.app.experimental.adb.ExperimentalRecording
import com.vrec.app.experimental.adb.LocalAdbMiddleware
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.vrec.app.Log
import com.vrec.app.Prefs
import com.vrec.app.recording.CallDirection
import com.vrec.app.recording.RecordingService
import com.vrec.app.recording.AdbFallbackNotice
import com.vrec.app.recording.RecordingFailureNotice
import com.vrec.app.recording.OverlayControlService
import androidx.core.app.NotificationCompat
import com.vrec.app.R

/**
 * Single authority for recording decisions, regardless of the source of a call signal.
 * Telecom owns a call's lifecycle when available; notifications and Accessibility only
 * enrich its details. Legacy phone-state/notification sessions remain safe fallbacks.
 */
object CallMonitor {
    private enum class Source { TELECOM, SIM, VOIP_NOTIFICATION, MANUAL }
    private data class Session(
        val id: String,
        val source: Source,
        var packageName: String? = null,
        var direction: CallDirection = CallDirection.UNKNOWN,
        var flowDirection: CallDirection = CallDirection.UNKNOWN,
        var number: String? = null,
        var name: String? = null,
        var originalCallerName: String? = null,
        var originalNameSource: String? = null,
        var callNameHistory: List<String> = emptyList(),
        var phoneNumbers: List<String> = emptyList(),
        var numberSource: String = "unknown",
        var nameSource: String = "unknown",
        var accountId: String? = null,
        var connectedAt: Long? = null,
        var shellObservedAt: Long? = null,
        var mediaType: String? = null,
        var active: Boolean = false,
        /** Found already in progress after this process restarted; the shell says which way it went. */
        var recovered: Boolean = false,
    ) {
        val isVoip: Boolean get() = source == Source.VOIP_NOTIFICATION ||
            (source == Source.TELECOM && direction == CallDirection.VOIP)
    }

    private val sessions = linkedMapOf<String, Session>()
    /** Reactive call-scoped manual action availability; no polling in Compose. */
    val manualCallAvailable = MutableStateFlow(false)

    @Synchronized
    private fun refreshManualCallAvailability(context: Context) {
        manualCallAvailable.value = sessions.values.count { session ->
            session.active && session.source != Source.MANUAL &&
                (!session.isVoip || Prefs.recordVoip(context))
        } == 1
    }

    /** UI-only identity. Never assign a caller across concurrent or unknown sessions. */
    data class LiveCaller(val name: String?, val number: String?, val appPackage: String?)

    @Synchronized
    fun liveCallerForShell(appPackage: String?, direction: CallDirection): LiveCaller? {
        val candidates = sessions.values.filter { session ->
            session.active && if (appPackage != null) {
                session.isVoip && session.packageName == appPackage
            } else {
                !session.isVoip && direction in setOf(CallDirection.INCOMING, CallDirection.OUTGOING) &&
                    (session.flowDirection == direction || session.direction == direction)
            }
        }
        if (candidates.size != 1) return null
        val session = candidates.single()
        return LiveCaller(session.originalCallerName ?: session.name, session.number, session.packageName)
    }
    private val handler = Handler(Looper.getMainLooper())
    private val modeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val masterModeMutex = Mutex()
    private val manualSegmentMutex = Mutex()
    // Automatic recording is attempted only once per active call session.
    // A user Stop must never trigger an automatic restart.
    private val autoAttempted = mutableSetOf<String>()
    private val suppressed = mutableSetOf<String>()
    private var recordingId: String? = null
    private var overlayDismissed = false
    private val recentlyEndedVoip = mutableMapOf<String, Long>()
    // A "Calling…" screen may disappear before WhatsApp posts an ACTIVE notification.
    // Carry only an explicit direction, briefly, until the same app's call is observed.
    private data class PendingVoipDirection(val value: CallDirection, val atMs: Long)
    private val pendingVoipDirections = mutableMapOf<String, PendingVoipDirection>()
    private const val VOIP_DIRECTION_WINDOW_MS = 45_000L
    private const val RECENT_CALL_GUARD_MS = 12_000L
    private const val CONTROL_CHANNEL = "vrec_call_controls"
    private const val CONTROL_ID = 84
    private var sawRinging = false
    private var pendingIncomingNumber: String? = null
    // Dialer notifications can precede SIM OFFHOOK. Keep only a short-lived,
    // call-scoped identity; never attribute an old notification to another call.
    private data class PendingDialerIdentity(
        val metadata: CallerMetadata,
        val status: String,
        val observedAt: Long,
    )
    private var pendingDialerIdentity: PendingDialerIdentity? = null
    private const val DIALER_IDENTITY_MAX_AGE_MS = 120_000L

    @Volatile var telecomBound = false
        private set

    @Synchronized
    fun onTelecomBound(bound: Boolean) {
        telecomBound = bound
        Log.i("InCallService bound=$bound")
    }

    @Synchronized
    fun onTelecomEvent(
        context: Context,
        id: String,
        state: Int,
        packageName: String?,
        voip: Boolean,
        flow: CallDirection,
        number: String?,
        name: String?,
        accountId: String?,
        connectedAt: Long?,
        videoCall: Boolean? = null,
        originalCallerName: String? = null,
        phoneNumbers: List<String> = emptyList(),
    ) {
        if (!Prefs.experimentalCallDetection(context) || !Prefs.recordingEnabled(context)) return
        if ((state == Call.STATE_DISCONNECTED || state == Call.STATE_DISCONNECTING) && id !in sessions) {
            Log.i("Capture diagnostic: duplicate Telecom termination ignored session=" + id)
            return
        }
        val session = sessions.getOrPut(id) { Session(id, Source.TELECOM) }
        session.packageName = packageName
        session.direction = if (voip) CallDirection.VOIP else flow
        if (flow == CallDirection.INCOMING || flow == CallDirection.OUTGOING) {
            session.flowDirection = flow
        } else if (voip && packageName != null) {
            applyPendingVoipDirection(session)
        }
        if (voip) {
            applyOriginalName(session, originalCallerName, "telecom")
            session.phoneNumbers = VoipIdentityPolicy.numbers(session.phoneNumbers, phoneNumbers, listOfNotNull(number))
        }
        session.accountId = accountId ?: session.accountId
        if (videoCall == true) session.mediaType = "VIDEO"
        else if (videoCall == false && session.mediaType == null) session.mediaType = "VOICE"
        val withheld = CallMetadataResolver.privateCallerLabel(number) ||
            CallMetadataResolver.privateCallerLabel(name)
        if (withheld && session.name == null) {
            session.name = "Private number"
            session.nameSource = "telecom-private"
        }
        if (!number.isNullOrBlank() && !withheld) {
            session.number = number
            session.numberSource = "telecom"
        }
        if (!name.isNullOrBlank() && !withheld) {
            session.name = name
            session.nameSource = "telecom"
        } else if (!voip && session.name == null && !session.number.isNullOrBlank()) {
            val contact = CallInfo.describe(context, session.number)
                ?.takeIf { it != session.number }
            if (contact != null) {
                session.name = contact
                session.nameSource = "contacts"
            }
        }
        if (voip && WhatsAppUnansweredCapture.isWhatsApp(packageName) &&
            flow == CallDirection.OUTGOING && session.shellObservedAt == null &&
            (state == Call.STATE_DIALING || state == Call.STATE_CONNECTING)) {
            // Ringback capture may start before answer. Keep the early journal
            // key when ACTIVE arrives so one call never looks like two candidates.
            session.shellObservedAt = System.currentTimeMillis()
        }
        val wasActive = session.active
        // HOLD is not proof that a newly observed outgoing call was answered.
        session.active = state == Call.STATE_ACTIVE ||
            (state == Call.STATE_HOLDING && wasActive)
        if (session.active && !wasActive) {
            session.connectedAt = connectedAt ?: System.currentTimeMillis()
        }
        if (state == Call.STATE_DISCONNECTED || state == Call.STATE_DISCONNECTING) {
            if (voip && packageName != null) {
                // Telecom may disconnect before WhatsApp retracts its call
                // notification. Do not re-detect that stale notification
                // as a brand-new recording session.
                recentlyEndedVoip[packageName] =
                    SystemClock.elapsedRealtime() + RECENT_CALL_GUARD_MS
                pendingVoipDirections.remove(packageName)
            }
            Log.i("Telecom call ended app=" + (packageName ?: "phone") + " state=" + state)
            remove(context, id)
            return
        }
        // Adopt an existing legacy SIM/notification recording instead of recording twice.
        val legacy = if (voip)
            sessions.values.firstOrNull { it.source == Source.VOIP_NOTIFICATION && it.packageName == packageName }
        else sessions["sim-legacy"]
        if (legacy != null) {
            legacy.connectedAt?.let {
                ShellCallMetadataJournal.forget(context.applicationContext, legacy.id + ":" + it)
            }
            if (session.mediaType == null || session.mediaType == "VOICE") {
                if (legacy.mediaType == "VIDEO") session.mediaType = "VIDEO"
            }
            // Retain the notification-owned title changes when Telecom adopts the call.
            if (legacy.callNameHistory.isNotEmpty()) {
                session.callNameHistory = legacy.callNameHistory
            }
            applyOriginalName(session, legacy.originalCallerName, legacy.originalNameSource ?: "unknown")
            session.phoneNumbers = VoipIdentityPolicy.numbers(session.phoneNumbers, legacy.phoneNumbers)
            if (session.number == null) { session.number = legacy.number; session.numberSource = legacy.numberSource }
            if (session.name == null) { session.name = legacy.name; session.nameSource = legacy.nameSource }
            if (session.flowDirection == CallDirection.UNKNOWN &&
                legacy.flowDirection in setOf(CallDirection.INCOMING, CallDirection.OUTGOING)) {
                session.flowDirection = legacy.flowDirection
            }
            if (recordingId == legacy.id) recordingId = id
            if (suppressed.remove(legacy.id)) suppressed.add(id)
            if (autoAttempted.remove(legacy.id)) autoAttempted.add(id)
            sessions.remove(legacy.id)
        }
        // The shell's off-hook signal is early for outgoing calls. Forward the
        // authoritative ACTIVE transition over the authenticated loopback link.
        // The shell ignores stale, repeated, incoming, and non-pending signals.
        if (!wasActive && state == Call.STATE_ACTIVE && !voip &&
            flow == CallDirection.OUTGOING &&
            Prefs.experimentalCallDetection(context)) {
            val app = context.applicationContext
            modeScope.launch {
                // Some devices publish Telecom ACTIVE just before the shell
                // callback gets OFFHOOK. Retry only for THIS still-active call;
                // do not cache an answer that could unlock the next call.
                repeat(8) {
                    val stillActive = synchronized(this@CallMonitor) {
                        sessions[id]?.active == true
                    }
                    if (!stillActive || !Prefs.recordingEnabled(app)) return@launch
                    if (ExperimentalCaptureDaemon.confirmOutgoingAnswered(app)) return@launch
                    delay(300L)
                }
                Log.w("Outgoing Telecom answer was not acknowledged by the shell helper")
            }
        }
        rememberShellIdentity(context, session)
        Log.i("Telecom call state=$state voip=$voip app=" + (packageName ?: "unknown") +
            " namePresent=" + (session.name != null) + " numberPresent=" + (session.number != null))
        reconcile(context)
        if (session.active && !wasActive && voip && packageName != null &&
            Prefs.autoRecord(context) && Prefs.recordVoip(context)) {
            verifyVoipShellCapture(context.applicationContext, id, packageName)
        }
    }

    /** A connected Telecom VoIP call does not prove shell audio started.
     * Check authenticated shell state without fabricating a recording or starting a
     * competing microphone recorder. Only this still-live call may be reconciled.
     */
    private fun verifyVoipShellCapture(context: Context, id: String, packageName: String) {
        modeScope.launch {
            delay(4_000L)
            val stillLive = synchronized(this@CallMonitor) {
                sessions[id]?.let { it.active && it.isVoip &&
                    it.packageName == packageName } == true
            }
            if (!stillLive || !Prefs.recordingEnabled(context) ||
                !Prefs.recordVoip(context) || !Prefs.autoRecord(context)) return@launch
            val snapshot = ExperimentalCaptureDaemon.captureSnapshot(context)
            val matchedFile = (snapshot as? ExperimentalCaptureDaemon.CaptureSnapshot.Recording)
                ?.file?.takeIf { file ->
                    com.vrec.app.experimental.daemon.ShellRecordingIdentity
                        .fromName(file)?.appPackage == packageName
                }
            if (matchedFile != null) {
                Log.i("Capture diagnostic: authenticated VoIP shell recording confirmed app=" +
                    packageName)
                // STARTED wakeups can fail while the shell file is live. Recover
                // only a matching authenticated filename; never guess by Telecom.
                if (!AdbFallbackNotice.enhancedActive.value) {
                    AdbFallbackNotice.reconcileAuthenticatedRecording(context, matchedFile)
                }
                return@launch
            }
            val stillUnrecorded = synchronized(this@CallMonitor) {
                sessions[id]?.let { it.active && it.isVoip &&
                    it.packageName == packageName } == true
            } && !AdbFallbackNotice.enhancedActive.value
            if (stillUnrecorded) {
                Log.w("Capture diagnostic: VoIP connected but shell recording unconfirmed" +
                    " app=" + packageName + " snapshot=" +
                    when (snapshot) {
                        is ExperimentalCaptureDaemon.CaptureSnapshot.Recording -> "RECORDING_OTHER_SOURCE"
                        ExperimentalCaptureDaemon.CaptureSnapshot.Paused -> "PAUSED"
                        ExperimentalCaptureDaemon.CaptureSnapshot.Idle -> "IDLE"
                        ExperimentalCaptureDaemon.CaptureSnapshot.Unavailable -> "UNAVAILABLE"
                    } + " voipArmed=" +
                    ExperimentalCaptureDaemon.voipArmed.value + " helperReady=" +
                    ExperimentalCaptureDaemon.ready.value)
                RecordingFailureNotice.warn(context,
                    "VoIP call detected, but audio capture was not confirmed. " +
                        "Check Enhanced VoIP capture, helper status and Diagnostics.")
            }
        }
    }

    @Synchronized
    fun onTelecomRemoved(context: Context, id: String) {
        if (id !in sessions) {
            Log.i("Capture diagnostic: duplicate Telecom removal ignored session=" + id)
            return
        }
        remove(context, id)
    }

    @Synchronized
    fun onSimState(context: Context, state: String?, number: String?) {
        if (!Prefs.recordingEnabled(context)) {
            if (state == "IDLE") {
                sawRinging = false
                pendingIncomingNumber = null
                pendingDialerIdentity = null
            }
            return
        }
        when (state) {
            "RINGING" -> {
                sawRinging = true
                if (!number.isNullOrBlank()) pendingIncomingNumber = number
            }
            "OFFHOOK" -> {
                if (sessions.values.any { it.source == Source.TELECOM && !it.isVoip }) return
                // Some VoIP calls also produce a cellular OFFHOOK broadcast.
                // A live, already identified Telecom VoIP call is authoritative;
                // never invent a second SIM owner for that same event.
                if (CallSourceConflictPolicy.suppressFallbackSimOffhook(
                        activeTelecomVoip = sessions.values.any {
                            it.source == Source.TELECOM && it.isVoip && it.active
                        },
                        knownCellularTelecom = sessions.values.any {
                            it.source == Source.TELECOM && !it.isVoip
                        },
                    )) {
                    Log.i("Ignoring phone-state OFFHOOK while a Telecom VoIP call is active")
                    return
                }
                if (OutgoingCallStartPolicy.waitForTelecomAnswer(
                        incomingRang = sawRinging,
                        telecomObserverBound = telecomBound,
                        advancedDetectionAvailable = Prefs.experimentalCallDetection(context) &&
                            CallDetectionAccess.isGranted(context))) {
                    // For outgoing calls, OFFHOOK includes dialing. Wait for
                    // Telecom STATE_ACTIVE instead of opening a silent recording.
                    Log.i("Outgoing call off-hook: waiting for Telecom answer confirmation")
                    return
                }
                val session = sessions.getOrPut("sim-legacy") {
                    val flow = if (sawRinging) CallDirection.INCOMING else CallDirection.OUTGOING
                    Session("sim-legacy", Source.SIM, direction = flow, flowDirection = flow)
                }
                if (!number.isNullOrBlank()) pendingIncomingNumber = number
                val phoneWithheld = CallMetadataResolver.privateCallerLabel(pendingIncomingNumber)
                if (phoneWithheld && session.name == null) {
                    session.name = "Private number"
                    session.nameSource = "phone-state-private"
                }
                if (session.number == null && !phoneWithheld) session.number = pendingIncomingNumber
                if (session.number != null) session.numberSource = "phone-state"
                if (session.name == null) {
                    session.name = CallInfo.describe(context, session.number)
                        ?.takeIf { it != session.number }
                    if (session.name != null) session.nameSource = "contacts"
                }
                // An incoming call notification may have been posted before OFFHOOK.
                // Only associate it with the same incoming ringing call, or a
                // just-active dialer call; never reuse it after IDLE.
                val cached = pendingDialerIdentity
                if (cached != null && SystemClock.elapsedRealtime() - cached.observedAt in 0..DIALER_IDENTITY_MAX_AGE_MS &&
                    (sawRinging || cached.status == "ACTIVE")) {
                    applyMetadata(session, cached.metadata)
                }
                pendingDialerIdentity = null
                session.active = true
                if (session.connectedAt == null) session.connectedAt = System.currentTimeMillis()
                rememberShellIdentity(context, session)
                reconcile(context)
            }
            "IDLE" -> {
                sawRinging = false
                pendingIncomingNumber = null
                pendingDialerIdentity = null
                remove(context, "sim-legacy")
            }
        }
    }

    /**
     * Called only for genuine call notifications from the source package. A notification
     * is never allowed to terminate or create an independent recording for a Telecom call.
     */
    @Synchronized
    fun onNotification(
        context: Context,
        packageName: String,
        isPhoneDialer: Boolean,
        status: String,
        metadata: CallerMetadata?,
        notificationFlow: CallDirection = CallDirection.UNKNOWN,
        mediaType: String? = null,
    ) {
        if (!Prefs.recordingEnabled(context)) return
        val candidates = sessions.values.filter { it.source == Source.TELECOM &&
            (it.packageName == packageName || (isPhoneDialer && !it.isVoip)) }
        val target = if (candidates.size == 1) candidates.single()
            else if (isPhoneDialer) sessions["sim-legacy"] else null

        if (target != null) {
            applyMetadata(target, metadata)
            if (mediaType == "VIDEO") target.mediaType = "VIDEO"
            else if (mediaType == "VOICE" && target.mediaType == null) target.mediaType = "VOICE"
            // Telecom remains authoritative; notification evidence may fill a gap.
            if (target.isVoip && target.flowDirection == CallDirection.UNKNOWN &&
                notificationFlow in setOf(CallDirection.INCOMING, CallDirection.OUTGOING)) {
                target.flowDirection = notificationFlow
            }
            if (target.id == recordingId) updateRecording(context, target)
            else if (target.isVoip) rememberShellIdentity(context, target)
            return
        }
        if (isPhoneDialer) {
            if (status == "IDLE") pendingDialerIdentity = null
            else if ((status == "RINGING" || status == "ACTIVE") && metadata != null) {
                pendingDialerIdentity = PendingDialerIdentity(
                    metadata, status, SystemClock.elapsedRealtime(),
                )
            }
            return
        }
        if (!Prefs.recordVoip(context)) return

        val id = "notif:" + packageName
        if (status == "IDLE") {
            recentlyEndedVoip.remove(packageName)
            pendingVoipDirections.remove(packageName)
        }
        else if (SystemClock.elapsedRealtime() <
            (recentlyEndedVoip[packageName] ?: 0L)) {
            // A late notification must not revive an already-ended Telecom call.
            return
        }
        if (status == "IDLE") {
            remove(context, id)
            return
        }
        val session = sessions.getOrPut(id) {
            Session(id, Source.VOIP_NOTIFICATION, packageName = packageName,
                direction = CallDirection.VOIP)
        }
        applyMetadata(session, metadata)
        if (mediaType == "VIDEO") session.mediaType = "VIDEO"
        else if (mediaType == "VOICE" && session.mediaType == null) session.mediaType = "VOICE"
        if (session.flowDirection == CallDirection.UNKNOWN &&
            notificationFlow in setOf(CallDirection.INCOMING, CallDirection.OUTGOING)) {
            session.flowDirection = notificationFlow
        }
        if (session.flowDirection == CallDirection.UNKNOWN) applyPendingVoipDirection(session)
        if (status == "ACTIVE") {
            session.active = true
            session.connectedAt = session.connectedAt ?: System.currentTimeMillis()
            // Persist even when the independent shell recorder already owns audio.
            // reconcile() intentionally returns early in that case.
            rememberShellIdentity(context, session)
        }
        reconcile(context)
    }

    private fun applyPendingVoipDirection(session: Session) {
        if (!session.isVoip || session.flowDirection != CallDirection.UNKNOWN) return
        val pkg = session.packageName ?: return
        val pending = pendingVoipDirections[pkg] ?: return
        val age = SystemClock.elapsedRealtime() - pending.atMs
        if (age in 0..VOIP_DIRECTION_WINDOW_MS) {
            session.flowDirection = pending.value
        } else {
            pendingVoipDirections.remove(pkg)
        }
    }

    /** Explicit call-screen direction is a hint, never proof that audio was captured.
     * A known Telecom direction is authoritative; generic "ongoing call" is ignored.
     */
    @Synchronized
    fun onAccessibilityCallDirection(
        context: Context, packageName: String, flow: CallDirection,
    ) {
        if (!Prefs.recordingEnabled(context) || !Prefs.recordVoip(context) ||
            flow !in setOf(CallDirection.INCOMING, CallDirection.OUTGOING)) return
        val matches = sessions.values.filter { it.isVoip && it.packageName == packageName }
        if (matches.size > 1) return
        val target = matches.singleOrNull()
        // Never cache a conflicting hint when Telecom or a notification has
        // already established this call's incoming/outgoing direction.
        if (target != null && target.flowDirection != CallDirection.UNKNOWN) return
        pendingVoipDirections[packageName] =
            PendingVoipDirection(flow, SystemClock.elapsedRealtime())
        if (target == null) return
        if (target.flowDirection == CallDirection.UNKNOWN) {
            applyPendingVoipDirection(target)
            if (target.id == recordingId) updateRecording(context, target)
            else rememberShellIdentity(context, target)
        }
    }

    @Synchronized
    fun needsScreenMetadata(packageName: String, phoneDialer: Boolean = false): Boolean {
        val candidates = sessions.values.filter {
            it.active && (it.packageName == packageName || (phoneDialer && !it.isVoip))
        }
        return candidates.size == 1 && (candidates.single().isVoip || candidates.single().name == null || candidates.single().number == null)
    }

    @Synchronized
    fun onAccessibilityMetadata(context: Context, packageName: String,
                                metadata: CallerMetadata, phoneDialer: Boolean = false) {
        val candidates = sessions.values.filter {
            it.active && (it.packageName == packageName || (phoneDialer && !it.isVoip))
        }
        if (candidates.size != 1) return // Never attach a caller to the wrong parallel call.
        val session = candidates.single()
        applyMetadata(session, metadata)
        if (recordingId == session.id) updateRecording(context, session)
        else rememberShellIdentity(context, session)
    }

    private fun applyOriginalName(session: Session, name: String?, source: String) {
        if (VoipIdentityPolicy.prefersCandidate(session.originalCallerName, session.originalNameSource, name, source)) {
            val verified = CallMetadataResolver.cleanAppName(name) ?: return
            session.originalCallerName = verified
            session.originalNameSource = source
            session.callNameHistory = VoipIdentityPolicy.updatedNameHistory(
                session.callNameHistory, verified)
        }
    }

    private fun applyMetadata(session: Session, candidate: CallerMetadata?) {
        if (candidate == null) return
        if (session.isVoip) {
            applyOriginalName(session, candidate.originalCallerName, candidate.source)
            if (!candidate.inferredNumber) session.phoneNumbers = VoipIdentityPolicy.numbers(
                session.phoneNumbers, candidate.phoneNumbers, listOfNotNull(candidate.number))
        }
        // Never replace a direct Telecom identity with a weaker inferred value.
        if (session.name == null && candidate.name != null) {
            session.name = candidate.name
            session.nameSource = candidate.source
        }
        if (session.number == null && candidate.number != null) {
            session.number = candidate.number
            session.numberSource = if (candidate.inferredNumber) "contacts-from-" + candidate.source
                else candidate.source
        }
    }

    private fun remove(context: Context, id: String) {
        val removed = sessions.remove(id)
        refreshManualCallAvailability(context)
        suppressed.remove(id)
        autoAttempted.remove(id)
        if (removed != null) {
            rememberShellIdentity(context, removed)
            Log.i("Call ended; closing session " + id)
        }
        if (recordingId == id) {
            recordingId = null
            RecordingService.stop(context.applicationContext, System.currentTimeMillis())
            // A distinct waiting call may start only after the previous file is saved.
            scheduleWaitingCall(context.applicationContext, 0)
        } else {
            reconcile(context)
        }
        if (!hasLiveCall()) {
            // Shell STARTED/ENDED events own capture state; Telecom may end first.
            overlayDismissed = false
            dismissCallControls(context)
            dismissOverlay(context)
        } else if (!AdbFallbackNotice.enhancedActive.value &&
            canRecordAgain()) {
            showCallControls(context)
        }
    }

    private fun scheduleWaitingCall(context: Context, retry: Int) {
        if (retry > 30 || sessions.values.none { it.active }) return
        handler.postDelayed({
            synchronized(this) {
                if (recordingId != null || sessions.values.none { it.active }) return@synchronized
                if (!AdbFallbackNotice.enhancedActive.value) {
                    reconcile(context)
                } else {
                    scheduleWaitingCall(context, retry + 1)
                }
            }
        }, 300L)
    }

    private fun reconcile(context: Context) {
        refreshManualCallAvailability(context)
        if (!Prefs.recordingEnabled(context)) return
        if (sessions.values.any { it.active && it.source != Source.MANUAL })
            com.vrec.app.experimental.adb.AdbLifecycle.watchLiveCall(context)
        val current = recordingId?.let(sessions::get)
        if (current != null) {
            updateRecording(context, current)
            return
        }
        // Do not start a second recording until the current one is finished.
        if (recordingId != null || !Prefs.autoRecord(context)) return
        if (AdbFallbackNotice.enhancedActive.value) return
        val selected = sessions.values.firstOrNull {
            it.active && it.id !in suppressed && it.id !in autoAttempted &&
                (!it.isVoip || Prefs.recordVoip(context))
        } ?: return
        autoAttempted.add(selected.id)
        rememberShellIdentity(context, selected)
        // The shell watcher owns automatic capture. This is a metadata
        // candidate, NOT a confirmed recording owner: the compatibility
        // RecordingService.start() cannot start a shell recording.
        Log.i("Call observed for shell capture: " + selected.source.name)
        if (!ExperimentalCaptureDaemon.ready.value) {
            RecordingFailureNotice.warn(context,
                "Call detected, but the recording helper is not ready. " +
                    "No capture is confirmed. Open VRec to restore ADB.")
        }
    }

    private fun rememberShellIdentity(context: Context, session: Session) {
        val started = session.shellObservedAt ?: session.connectedAt ?: return
        val kind = if (session.isVoip) CallDirection.VOIP else session.direction
        if (kind == CallDirection.UNKNOWN) return
        ShellCallMetadataJournal.remember(context.applicationContext,
            session.id + ":" + started, started,
            kind, session.packageName, session.name, session.number,
            session.numberSource, session.flowDirection, session.mediaType,
            originalCallerName = session.originalCallerName, phoneNumbers = session.phoneNumbers,
            callNameHistory = session.callNameHistory)
    }

    private fun updateRecording(context: Context, session: Session) {
        rememberShellIdentity(context, session)
        RecordingService.updateMetadata(context.applicationContext,
            session.direction, session.originalCallerName ?: session.name ?: session.number, session.number,
            session.packageName, session.accountId, session.numberSource,
            session.flowDirection.name)
    }

    /** A confirmed user Stop must suppress automatic capture, including notification Stop. */
    @Synchronized
    fun onShellStopConfirmed(context: Context) {
        val id = recordingId
        if (id != null) {
            suppressed.add(id)
            recordingId = null
            if (id == "manual") sessions.remove(id)
        }
        // The shell may have started autonomously, without a legacy session owner.
        // Suppress every active session until its real call ends.
        sessions.values.filter { it.active }.forEach { suppressed.add(it.id) }
        AdbFallbackNotice.shellStoppedByUser(context.applicationContext)
        if (hasLiveCall() && canRecordAgain()) showCallControls(context)
    }

    /** A user Stop suppresses automatic restart for the remainder of the live call. */
    @Synchronized
    fun userStop(context: Context) {
        if (!AdbFallbackNotice.enhancedActive.value) return
        val app = context.applicationContext
        modeScope.launch {
            val result = ExperimentalCaptureDaemon.captureControl(app, 'S')
            if (result == "STOPPED") {
                onShellStopConfirmed(app)
                Log.i("User stopped shell recording")
            } else {
                Log.w("Shell recording stop was not confirmed")
            }
        }
    }

    /**
     * Manual capture is supported only when the authenticated shell watcher
     * confirms one active cellular or enabled VoIP call. Never advertise a phantom recording.
     * The shell's STARTED wake owns the UI recording state.
     */
    private suspend fun stopUnexpectedManualStart(context: Context, filename: String) {
        val snapshot = ExperimentalCaptureDaemon.captureSnapshot(context)
        // Don't stop a different call if the original segment has already ended.
        if (snapshot is ExperimentalCaptureDaemon.CaptureSnapshot.Recording &&
            snapshot.file == filename) {
            val result = ExperimentalCaptureDaemon.captureControl(context, 'S')
            if (result != "STOPPED") {
                RecordingFailureNotice.warn(context,
                    "Could not confirm that the unexpected recording stopped. Check VRec diagnostics.",
                    keepUntilDismissed = true)
            }
        } else if (snapshot == ExperimentalCaptureDaemon.CaptureSnapshot.Unavailable) {
            RecordingFailureNotice.warn(context,
                "Cannot verify whether the unexpected shell recording stopped. Restore the helper.",
                keepUntilDismissed = true)
        }
    }

    /**
     * Android can replace VRec's process in the middle of a call. The call's start was then
     * announced to the old process only, so ask the phone itself whether a SIM call is still
     * going on. Without this, Record stays unavailable until the next call.
     */
    @Synchronized
    fun recoverLiveSimCall(context: Context): Boolean {
        val app = context.applicationContext
        if (sessions.isNotEmpty() || !Prefs.recordingEnabled(app)) return false
        val permitted = app.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) ==
            PackageManager.PERMISSION_GRANTED
        val offHook = permitted && runCatching {
            @Suppress("DEPRECATION")
            app.getSystemService(TelephonyManager::class.java)?.callState ==
                TelephonyManager.CALL_STATE_OFFHOOK
        }.getOrDefault(false)
        val audioMode = app.getSystemService(AudioManager::class.java)?.mode ?: AudioManager.MODE_NORMAL
        if (!LiveCallRecoveryPolicy.isLiveSimCall(offHook, audioMode)) return false
        val session = Session("sim-legacy", Source.SIM, active = true, recovered = true,
            shellObservedAt = System.currentTimeMillis())
        sessions[session.id] = session
        // The shell helper has been following this call all along. Offer Record, never restart it.
        autoAttempted.add(session.id)
        refreshManualCallAvailability(app)
        Log.i("Recovered a SIM call that was already in progress")
        return true
    }

    private fun requestManualSegment(context: Context, expectedSession: String?, again: Boolean) {
        val app = context.applicationContext
        modeScope.launch {
            var problem: ManualStartProblem? = null
            val sessionId = synchronized(this@CallMonitor) {
                recoverLiveSimCall(app)
                val live = sessions.values.filter { it.active && it.source != Source.MANUAL }
                val candidates = live.filter {
                    (!it.isVoip || Prefs.recordVoip(app)) &&
                        (!again || it.id in suppressed) &&
                        (expectedSession == null || it.id == expectedSession)
                }
                problem = ManualStartPolicy.problem(Prefs.recordingEnabled(app),
                    AdbFallbackNotice.enhancedActive.value, live.size, candidates.size)
                if (problem == null) candidates.singleOrNull()?.id else null
            }
            if (sessionId == null) {
                val reason = problem ?: ManualStartProblem.NO_CALL
                Log.w("Manual shell capture not started: " + reason.name)
                RecordingFailureNotice.warn(app, reason.message)
                return@launch
            }
            manualSegmentMutex.withLock {
                val stillEligible = synchronized(this@CallMonitor) {
                    Prefs.recordingEnabled(app) && !AdbFallbackNotice.enhancedActive.value &&
                        sessions[sessionId]?.let {
                            it.active && (!it.isVoip || Prefs.recordVoip(app))
                        } == true
                }
                if (!stillEligible) return@withLock
                val expected = synchronized(this@CallMonitor) {
                    sessions[sessionId]?.let { Triple(it.packageName, it.direction, it.isVoip) }
                } ?: return@withLock
                val result = ExperimentalCaptureDaemon.startCurrentCall(app)
                val recoveredDirection = result.getOrNull()?.let {
                    com.vrec.app.experimental.daemon.ManualCaptureIdentityPolicy.simDirection(it)
                }?.takeIf {
                    synchronized(this@CallMonitor) { sessions[sessionId]?.recovered == true }
                }
                if (result.isSuccess && recoveredDirection == null &&
                    !com.vrec.app.experimental.daemon.ManualCaptureIdentityPolicy.matches(
                        result.getOrThrow(), expected.first, expected.second, expected.third)) {
                    Log.w("Manual shell start source did not match selected call; stopping segment")
                    stopUnexpectedManualStart(app, result.getOrThrow())
                    RecordingFailureNotice.warn(app,
                        "Shell selected another call source; rejected its recording identity.")
                    return@withLock
                }
                if (result.isSuccess && !synchronized(this@CallMonitor) {
                        sessions[sessionId]?.let { it.active && it.packageName == expected.first } == true
                    }) {
                    // The call ended or changed while COMMAND_START was running.
                    stopUnexpectedManualStart(app, result.getOrThrow())
                    Log.w("Manual shell capture rejected because the chosen call ended during start")
                    return@withLock
                }
                if (result.isSuccess) {
                    synchronized(this@CallMonitor) {
                        if (sessions[sessionId]?.active == true &&
                            sessions[sessionId]?.packageName == expected.first) {
                            suppressed.add(sessionId)
                            autoAttempted.add(sessionId)
                            recordingId = sessionId
                            sessions[sessionId]?.let {
                                if (recoveredDirection != null) {
                                    it.direction = recoveredDirection
                                    it.flowDirection = recoveredDirection
                                    it.recovered = false
                                }
                                rememberShellIdentity(app, it)
                            }
                            dismissCallControls(app)
                        }
                    }
                    Log.i("Authenticated shell confirmed manual recording segment")
                } else {
                    Log.w("Manual shell recording was not confirmed")
                    RecordingFailureNotice.warn(app,
                        ManualStartPolicy.notConfirmed(ExperimentalCaptureDaemon.ready.value))
                }
            }
        }
    }

    fun userRecordAgain(context: Context, expectedSession: String? = null) {
        requestManualSegment(context, expectedSession, again = true)
    }

    fun manualStart(context: Context) {
        requestManualSegment(context, null, again = false)
    }

    @Synchronized
    fun manualStop(context: Context) = userStop(context)

    @Synchronized
    fun hasLiveCall(): Boolean = sessions.values.any {
        it.active && it.source != Source.MANUAL
    }

    /**
     * A handoff is allowed only for an actively tracked cellular call. The
     * shell daemon has its own independent watcher and must verify it too.
     */
    @Synchronized
    fun canHandoffToAdb(): Boolean {
        val current = recordingId?.let(sessions::get) ?: return false
        return current.active && !current.isVoip &&
            (current.direction == CallDirection.INCOMING ||
                current.direction == CallDirection.OUTGOING)
    }

    /** The saved standard segment gave way to a verified shell segment. */
    @Synchronized
    fun onAdbHandoffComplete(context: Context) {
        val id = recordingId
        recordingId = null
        if (id != null) autoAttempted.add(id)
        dismissCallControls(context)
        dismissOverlay(context)
        Log.i("Shell capture owns active cellular call")
    }

    @Synchronized
    fun canRecordAgain(): Boolean = recordingId == null && sessions.values.any {
        it.active && it.source != Source.MANUAL && it.id in suppressed
    }

    @Synchronized
    fun activeVoipPackages(): Set<String> = sessions.values
        // Telecom already owns its own lifecycle. Poll only independent
        // notification-based sessions, not all WhatsApp Telecom sessions.
        .filter { it.active && it.source == Source.VOIP_NOTIFICATION &&
            it.packageName != null }
        .mapNotNull { it.packageName }.toSet()

    @Synchronized
    fun overlayWasDismissed(): Boolean = overlayDismissed

    @Synchronized
    fun onOverlayDismissed() { overlayDismissed = true }

    /** Finalization is complete; the user can start a new segment, not automatic capture. */
    @Synchronized
    fun onRecordingFinalized(context: Context) {
        val orphan = recordingId
        if (orphan != null && !AdbFallbackNotice.enhancedActive.value) {
            recordingId = null
            suppressed.add(orphan)
        }
        if (hasLiveCall() && canRecordAgain() && Prefs.recordingEnabled(context)) {
            showCallControls(context)
        } else {
            dismissCallControls(context)
            if (!hasLiveCall()) dismissOverlay(context)
        }
    }

    private fun showCallControls(context: Context) {
        val session = sessions.values.firstOrNull {
            it.active && it.id in suppressed && it.source != Source.MANUAL
        } ?: return
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && manager.getNotificationChannel(CONTROL_CHANNEL) == null) {
            manager.createNotificationChannel(NotificationChannel(
                CONTROL_CHANNEL, "Call recording controls", NotificationManager.IMPORTANCE_LOW))
        }
        val intent = Intent(context, CallControlReceiver::class.java)
            .setAction(CallControlReceiver.ACTION_RECORD_AGAIN)
            .putExtra(CallControlReceiver.EXTRA_SESSION_ID, session.id)
        val action = PendingIntent.getBroadcast(context, 84, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, CONTROL_CHANNEL)
            .setSmallIcon(com.vrec.app.R.drawable.ic_stat_app)
            .setContentTitle("Recording stopped")
            .setContentText("Call still active · Tap Record to start another file")
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .addAction(0, "Record", action)
            .build()
        runCatching { manager.notify(CONTROL_ID, notification) }
            .onFailure { Log.w("Could not show Record-again notification", it) }
    }

    private fun dismissCallControls(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(CONTROL_ID)
    }

    private fun dismissOverlay(context: Context) {
        // Stopping an existing overlay service is allowed while VRec is in the
        // background; sending ACTION_DISMISS with startService() can be rejected
        // by Android background-service restrictions.
        runCatching {
            context.stopService(Intent(context, OverlayControlService::class.java))
        }.onFailure { Log.w("Could not dismiss recording overlay", it) }
    }

    /**
     * Master switch used by both standard recording and the independent shell daemon.
     * Clear active call sessions when switched off so reenabling cannot resume an old call.
     */
    @Synchronized
    fun setRecordingEnabled(context: Context, enabled: Boolean) {
        // Do not tear down shell capture/session ownership while a call is
        // active. Home locks the switch; this guards other callers too.
        if (AdbFallbackNotice.enhancedActive.value ||
            RecordingService.state.value !is RecordingService.State.Idle) {
            Log.i("Automatic recording toggle ignored during active capture lifecycle")
            return
        }
        Prefs.setRecordingEnabled(context, enabled)
        if (!enabled) {
            AdbFallbackNotice.clear()
            AdbFallbackNotice.endHandoff()
            recordingId = null
            sessions.clear()
            refreshManualCallAvailability(context)
            suppressed.clear()
            autoAttempted.clear()
            recentlyEndedVoip.clear()
            pendingVoipDirections.clear()
            overlayDismissed = false
            dismissCallControls(context)
            dismissOverlay(context)
            sawRinging = false
            pendingIncomingNumber = null
        }
        val appContext = context.applicationContext
        modeScope.launch {
            // Ordering is essential when the user quickly switches Off / On.
            // Read the CURRENT preference inside the serialized section; an
            // older Off coroutine cannot disable a newer On choice afterwards.
            masterModeMutex.withLock {
                // The global Recording switch also attempts VRec's built-in local
                // ADB setup when Enhanced ADB was chosen. No external Termux.
                // If Android has never authorized adbd, explain the necessary
                // system step; never treat the app UID as shell UID 2000.
                if (Prefs.recordingEnabled(appContext)) {
                    LocalAdbMiddleware.setup(appContext)
                }
                var applied = false
                repeat(3) { attempt ->
                    if (!applied) {
                        applied = ExperimentalCaptureDaemon.setMode(appContext,
                            Prefs.recordingEnabled(appContext))
                        if (!applied && attempt < 2) delay(400L)
                    }
                }
                if (!applied && ExperimentalCaptureDaemon.ready.value) {
                    ExperimentalCaptureDaemon.message.value =
                        "Recording switch changed, but the enhanced shell recorder did not " +
                        "confirm the new state. Reconnect ADB and verify before sensitive calls."
                    Log.w("Enhanced recording master switch could not be verified")
                }
            }
        }
        Log.i("Recording function " + if (enabled) "enabled" else "disabled")
    }

    val isRecording: Boolean @Synchronized get() = recordingId != null
}
