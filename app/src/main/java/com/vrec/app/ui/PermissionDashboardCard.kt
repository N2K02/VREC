package com.vrec.app.ui

import dev.n2k02.theme.N2K02DashboardTone
import dev.n2k02.theme.N2K02DashboardSectionHeader
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.platform.LocalDensity

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Icon
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vrec.app.calls.CallDetectionAccess
import com.vrec.app.Prefs
import com.vrec.app.calls.VoipNotifListener
import com.vrec.app.calls.VrecAccessibilityService
import com.vrec.app.experimental.adb.AdbForegroundSetup
import com.vrec.app.experimental.adb.LocalAdbMiddleware
import com.vrec.app.experimental.adb.ExperimentalRecording
import com.vrec.app.experimental.daemon.AdbPrivilegedApiHelper
import com.vrec.app.experimental.daemon.ExperimentalCaptureDaemon
import kotlinx.coroutines.launch

/** Actual Android grants, not the permissions we merely requested. */
internal object PermissionDashboardPolicy {
    fun visibleFor(isMicrophone: Boolean): Boolean = !isMicrophone

    fun requiredForRecording(label: String): Boolean = label == "Phone state"

    fun grantedCount(grants: List<Boolean>): Int = grants.count { it }

    fun permissionBadge(granted: Boolean): String = if (granted) "Granted" else "Not granted"

    enum class IconKind { PHONE, HISTORY, PEOPLE, NOTIFICATIONS, ACCESSIBILITY, OVERLAY, SECURITY, MIC, VISIBILITY }
    fun iconKind(label: String): IconKind = when (label) {
        "Phone state" -> IconKind.PHONE
        "Call history" -> IconKind.HISTORY
        "Contacts" -> IconKind.PEOPLE
        "Notifications", "Call notification access" -> IconKind.NOTIFICATIONS
        "Accessibility" -> IconKind.ACCESSIBILITY
        "Floating controls" -> IconKind.OVERLAY
        "Advanced detection" -> IconKind.VISIBILITY
        "Microphone" -> IconKind.MIC
        else -> IconKind.SECURITY
    }

    fun badgeColor(granted: Boolean): Color = if (granted) Color(0xFF2E7D32) else Color(0xFFC62828)
}

/** Android controls special access; only runtime grants are requested directly. */
internal fun permissionIntent(label: String): String = when (label) {
    "Accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
    "Call notification access" -> Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
    "Floating controls" -> Settings.ACTION_MANAGE_OVERLAY_PERMISSION
    else -> Settings.ACTION_APPLICATION_DETAILS_SETTINGS
}

@Composable
fun PermissionDashboardCard() {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var expanded by remember { androidx.compose.runtime.mutableStateOf(false) }
    var actionMessage by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    var working by remember { androidx.compose.runtime.mutableStateOf(false) }
    val runtimePermission = mapOf(
        "Phone state" to Manifest.permission.READ_PHONE_STATE,
        "Call history" to Manifest.permission.READ_CALL_LOG,
        "Contacts" to Manifest.permission.READ_CONTACTS,
        "Notifications" to Manifest.permission.POST_NOTIFICATIONS,
        "Microphone" to Manifest.permission.RECORD_AUDIO,
    )
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { tick++ }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) tick++
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    // Observe real grant/helper transitions instead of polling Android every
    // five seconds while Home is visible. ON_RESUME still catches Settings changes.
    val grants by com.vrec.app.experimental.adb.AdbPermissionBootstrap.status.collectAsState()
    val helperReady by ExperimentalCaptureDaemon.ready.collectAsState()
    val foregroundBusy by AdbForegroundSetup.busy.collectAsState()
    val helperState by AdbPrivilegedApiHelper.state.collectAsState()
    val permissions = remember(tick, helperReady, helperState, grants) {
        fun granted(name: String) =
            context.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED
        buildList {
            add("Phone state" to granted(Manifest.permission.READ_PHONE_STATE))
            add("Call history" to granted(Manifest.permission.READ_CALL_LOG))
            add("Contacts" to granted(Manifest.permission.READ_CONTACTS))
            if (Build.VERSION.SDK_INT >= 33)
                add("Notifications" to granted(Manifest.permission.POST_NOTIFICATIONS))
            if (PermissionDashboardPolicy.visibleFor(true))
                add("Microphone" to granted(Manifest.permission.RECORD_AUDIO))
            add("Accessibility" to VrecAccessibilityService.isEnabled(context))
            add("Call notification access" to VoipNotifListener.isEnabled(context))
            add("Floating controls" to (Build.VERSION.SDK_INT < 23 ||
                Settings.canDrawOverlays(context)))
            if (Build.VERSION.SDK_INT >= 31)
                add("Advanced detection" to CallDetectionAccess.isGranted(context))
        }
    }
    fun tryGrant(label: String) {
        if (working || foregroundBusy) return
        actionMessage = null
        val runtime = runtimePermission[label]
        if (label in setOf("Phone state", "Call history", "Contacts", "Notifications", "Advanced detection")) {
            scope.launch {
                working = true
                try {
                    val shell = ExperimentalRecording.status.value
                    val authorized = shell.connected && shell.shellUid == 2000 &&
                        com.vrec.app.experimental.adb.AdbTransport.isConnected
                    // A runtime permission can be requested without ADB. Avoid
                    // making Android's permission dialog depend on shell access.
                    val result = if (authorized)
                        com.vrec.app.experimental.adb.AdbPermissionBootstrap.grantEligible(context)
                    else null
                    val stillDenied = runtime != null &&
                        context.checkSelfPermission(runtime) != PackageManager.PERMISSION_GRANTED
                    actionMessage = when {
                        result != null && result.finished && result.unavailable.isEmpty() ->
                            "Android permission checks completed."
                        result != null && result.finished -> result.unavailable.joinToString("; ")
                        label == "Advanced detection" ->
                            "Advanced Telecom detection needs verified shell UID 2000. Use the selected connection to repair the helper; this AppOp is optional."
                        else -> "Android can request this permission directly."
                    }
                    if (stillDenied) {
                        // Restricted call log permission may still require
                        // Android installer allowlisting or special approval.
                        actionMessage = if (label == "Call history")
                            "Requesting Call history. Android may require restricted-settings approval in App info."
                        else "Requesting $label from Android."
                        launcher.launch(runtime!!)
                    } else if (label == "Advanced detection" &&
                        !CallDetectionAccess.isGranted(context)) {
                        actionMessage = "Advanced Telecom detection is optional; recording can still use standard call-state detection."
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    actionMessage = "Could not check $label: " +
                        (failure.message ?: "Android permission request failed") +
                        ". Open Android App info > Permissions."
                } finally {
                    working = false
                    tick++
                }
            }
        } else if (runtime != null) {
            launcher.launch(runtime)
        } else if (label == "Recording helper") {
            // Start is application-owned so navigation to Android Settings
            // cannot cancel an in-progress pairing or shell launch.
            actionMessage = if (AdbForegroundSetup.begin(context))
                "Starting recording helper. Status updates automatically."
            else "Setup is unavailable right now. Check recorder status and try again."
        } else {
            val action = permissionIntent(label)
            val intent = android.content.Intent(action).apply {
                if (action == Settings.ACTION_MANAGE_OVERLAY_PERMISSION ||
                    action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    data = android.net.Uri.parse("package:${context.packageName}")
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(intent) }.onFailure {
                actionMessage = "Android settings could not be opened."
            }
        }
    }
    val required = permissions.filter { PermissionDashboardPolicy.requiredForRecording(it.first) }
    val optional = permissions.filterNot { PermissionDashboardPolicy.requiredForRecording(it.first) }
    val requiredReady = required.all { it.second }
    val permissionColumns = if (LocalDensity.current.fontScale >= 1.3f) 1 else 2
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = HomePanelStyle.color(),
        border = HomePanelStyle.border(),
        shadowElevation = 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            N2K02DashboardSectionHeader(
                title = "Android permissions",
                subtitle = "Required and optional access",
                icon = Icons.Rounded.VerifiedUser,
                tone = if (requiredReady) N2K02DashboardTone.GOOD else N2K02DashboardTone.WARN,
                status = if (requiredReady) "Required granted" else "Action needed",
                modifier = Modifier.heightIn(min = 48.dp).clickable { expanded = !expanded },
                compact = true,
                trailingAction = {
                    Icon(
                        if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = if (expanded) "Collapse Android permissions" else "Expand Android permissions",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
            )
            if (expanded) {
                listOf("Required for call detection" to required, "Optional features" to optional)
                    .forEach { (heading, items) ->
                    Text(heading, style = MaterialTheme.typography.titleSmall)
                    items.chunked(permissionColumns).forEach { group ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            group.forEach { (label, granted) ->
                                val tone = when {
                                    granted -> N2K02DashboardTone.GOOD
                                    PermissionDashboardPolicy.requiredForRecording(label) -> N2K02DashboardTone.WARN
                                    else -> N2K02DashboardTone.NEUTRAL
                                }
                                val colors = tone.colorsFor(MaterialTheme.colorScheme.surfaceContainerLow)
                                val accent = colors.ink
                                Surface(
                                    shape = RoundedCornerShape(15.dp),
                                    color = colors.container,
                                    border = BorderStroke(0.75.dp, colors.border),
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                                        .then(if (!granted) Modifier.clickable { tryGrant(label) } else Modifier),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 11.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        val icon = when (PermissionDashboardPolicy.iconKind(label)) {
                                            PermissionDashboardPolicy.IconKind.PHONE -> Icons.Rounded.Phone
                                            PermissionDashboardPolicy.IconKind.HISTORY -> Icons.Rounded.History
                                            PermissionDashboardPolicy.IconKind.PEOPLE -> Icons.Rounded.People
                                            PermissionDashboardPolicy.IconKind.NOTIFICATIONS -> Icons.Rounded.Notifications
                                            PermissionDashboardPolicy.IconKind.ACCESSIBILITY -> Icons.Rounded.AccessibilityNew
                                            PermissionDashboardPolicy.IconKind.OVERLAY -> Icons.Rounded.Layers
                                            PermissionDashboardPolicy.IconKind.SECURITY -> Icons.Rounded.Security
                                            PermissionDashboardPolicy.IconKind.MIC -> Icons.Rounded.Mic
                                            PermissionDashboardPolicy.IconKind.VISIBILITY -> Icons.Rounded.Visibility
                                        }
                                        Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(label, style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Medium)
                                            Text(
                                                if (granted) "Granted" else "Not granted",
                                                color = accent,
                                                style = MaterialTheme.typography.labelSmall,
                                            )
                                        }
                                    }
                                }
                            }
                            repeat(permissionColumns - group.size) {
                                androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            // Helper health is a service state, not an Android permission.
            // A broken helper must never make all granted permissions look denied.
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    when {
                        helperReady && helperState == AdbPrivilegedApiHelper.State.RUNNING ->
                            "Recording helper: Ready"
                        foregroundBusy || helperState == AdbPrivilegedApiHelper.State.STARTING ->
                            "Recording helper: Starting…"
                        else -> "Recording helper: Needs repair"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = when {
                        helperReady && helperState == AdbPrivilegedApiHelper.State.RUNNING -> N2K02DashboardTone.GOOD.uiAccent
                        foregroundBusy || helperState == AdbPrivilegedApiHelper.State.STARTING -> N2K02DashboardTone.WARN.uiAccent
                        else -> N2K02DashboardTone.ERROR.uiAccent
                    },
                    modifier = Modifier.weight(1f),
                )
                if (!helperReady || helperState != AdbPrivilegedApiHelper.State.RUNNING) {
                    OutlinedButton(onClick = { tryGrant("Recording helper") },
                        enabled = !foregroundBusy && !working) { Text("Repair") }
                }
            }
            if (requiredReady && (!helperReady || helperState != AdbPrivilegedApiHelper.State.RUNNING)) {
                Text("Required Android access is granted. The recording helper is a separate service; repair it when no call is active.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(if (working) "Checking Android access…" else
                "Optional access enables extras like caller details and floating controls. A missing optional grant does not block normal call recording.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            actionMessage?.let {
                Text(it, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            } // expanded permission details
        }
    }
}
