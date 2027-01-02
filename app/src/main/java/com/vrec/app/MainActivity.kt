package com.vrec.app

import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.luminance
import androidx.core.view.WindowInsetsControllerCompat

import android.Manifest
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.AccessTime
import androidx.compose.material.icons.rounded.Storage
import dev.n2k02.theme.N2K02DashboardMetric
import dev.n2k02.theme.N2K02DashboardMetricGrid
import dev.n2k02.theme.N2K02DashboardMetricItem
import dev.n2k02.theme.N2K02DashboardSectionHeader
import dev.n2k02.theme.N2K02DashboardStatusChip
import dev.n2k02.theme.N2K02DashboardTone
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import java.lang.ref.WeakReference
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vrec.app.calls.CallMonitor
import com.vrec.app.recording.RecordingService
import com.vrec.app.recording.RecordingStore
import com.vrec.app.recording.RecordingLibraryStats
import com.vrec.app.recording.AdbFallbackNotice
import com.vrec.app.recording.RecordingFailureNotice
import com.vrec.app.experimental.adb.LocalWirelessAdb
import com.vrec.app.experimental.adb.ExperimentalRecording
import com.vrec.app.experimental.daemon.ExperimentalCaptureDaemon
import com.vrec.app.experimental.daemon.AdbPrivilegedApiHelper
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.rememberCoroutineScope
import com.vrec.app.ui.RecordingsList
import com.vrec.app.experimental.adb.ConnectionBackend
import com.vrec.app.ui.SettingsDestination
import com.vrec.app.ui.SettingsScreen
import com.vrec.app.ui.RecordingBackupPage
import com.vrec.app.ui.HomeRecorderPresentation
import com.vrec.app.ui.rememberShizukuStatus
import com.vrec.app.experimental.adb.ShizukuPermissionSetup
import com.vrec.app.experimental.adb.AdbForegroundSetup
import com.vrec.app.experimental.adb.LocalAdbMiddleware
import androidx.compose.ui.graphics.vector.ImageVector
import com.vrec.app.ui.rememberReadiness
import com.vrec.app.ui.theme.VrecTheme
import com.vrec.app.ui.HomePanelStyle
import com.vrec.app.update.UpdateScreen

private enum class Screen { HOME, RECORDINGS, SETTINGS }

class MainActivity : ComponentActivity() {

    companion object {
        const val ACTION_OPEN_ADB_SETUP = "com.vrec.app.action.OPEN_ADB_SETUP"
        private const val REQUEST_ADB_LOCAL_NETWORK = 3701
        private val shutdownScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private val shutdownBusy = MutableStateFlow(false)
        internal val shuttingDown = shutdownBusy.asStateFlow()
        private val backendRelaunch = VrecQuitSafety.ForegroundRelaunch()
        private var resumedActivity: WeakReference<MainActivity>? = null
    }

    private var openAdbSetup by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.init(applicationContext)
        LiveUpdater.init(this)
        // Draw behind system bars; Scaffold/Material components apply safe system-bar insets.
        enableEdgeToEdge()
        openAdbSetup = intent?.action == ACTION_OPEN_ADB_SETUP
        // Do not restart the old backend if the Activity is recreated mid-switch.
        if (!shutdownBusy.value && !backendRelaunch.pending) {
            resumeRecorderSession(savedInstanceState == null)
        }
        setContent {
            VrecTheme {
                val lightStatus = MaterialTheme.colorScheme.background.luminance() > 0.179f
                val lightNavigation = MaterialTheme.colorScheme.surfaceContainer.luminance() > 0.179f
                SideEffect {
                    WindowInsetsControllerCompat(window, window.decorView).apply {
                        isAppearanceLightStatusBars = lightStatus
                        isAppearanceLightNavigationBars = lightNavigation
                    }
                }
                App(openAdbSetup = openAdbSetup, onAdbSetupHandled = { openAdbSetup = false })
            }
        }
    }

    private fun resumeRecorderSession(freshOpen: Boolean) {
        // A new task starts the saved backend after safe Quit or a backend switch.
        if (freshOpen) {
            if (com.vrec.app.experimental.adb.AdbLifecycle.quitting) {
                AdbPrivilegedApiHelper.resumeStarts()
            }
            com.vrec.app.experimental.adb.AdbUserChoices.setManuallyStopped(applicationContext, false)
            com.vrec.app.experimental.adb.AdbUserChoices.markUserOpenedThisBoot(applicationContext)
        }
        com.vrec.app.recording.RecordingCleanupWorker.schedule(applicationContext)
        com.vrec.app.experimental.adb.AdbLifecycle.startBackground(applicationContext)
    }

    internal fun requestAdbNetworkAccess() {
        if (ConnectionBackend.needsInitialChoice(this) || ConnectionBackend.active != ConnectionBackend.ADB) return
        // Keep this explicit: Android 17 may gate even this-phone ADB discovery.
        if (dev.n2k02.adb.core.AdbNetworkAccess.requiresPermission(this) &&
            !dev.n2k02.adb.core.AdbNetworkAccess.granted(this)) {
            requestPermissions(arrayOf(dev.n2k02.adb.core.AdbNetworkAccess.PERMISSION), REQUEST_ADB_LOCAL_NETWORK)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_ADB_LOCAL_NETWORK ||
            ConnectionBackend.active != ConnectionBackend.ADB ||
            ConnectionBackend.needsInitialChoice(this) || isFinishing || shutdownBusy.value) return
        val permissionIndex = permissions.indexOf(dev.n2k02.adb.core.AdbNetworkAccess.PERMISSION)
        if (grantResults.getOrNull(permissionIndex) == PackageManager.PERMISSION_GRANTED &&
            dev.n2k02.adb.core.AdbNetworkAccess.granted(this)) {
            // Network access permits discovery only. The helper still waits for
            // successful Android authorization and a live UID-2000 shell.
            com.vrec.app.experimental.adb.AdbForegroundSetup.begin(this)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == ACTION_OPEN_ADB_SETUP) openAdbSetup = true
    }

    override fun onResume() {
        super.onResume()
        resumedActivity = WeakReference(this)
        if (dispatchBackendRelaunch()) return
        LiveUpdater.onResume(this)
        if (!shutdownBusy.value && !backendRelaunch.pending) ShizukuPermissionSetup.resumeAuthorizedSetup(this)
        // AdbLifecycle owns recovery; do not launch a competing 30-second loop.
        CallMonitor.recoverLiveSimCall(this)
    }

    override fun onPause() {
        if (resumedActivity?.get() === this) resumedActivity = null
        super.onPause()
    }

    /** Never request a new task from the background or from an old rotated Activity. */
    private fun dispatchBackendRelaunch(): Boolean = try {
        backendRelaunch.dispatch(resumedActivity?.get() === this && !isFinishing && !isDestroyed) {
            startActivity(Intent(this, MainActivity::class.java)
                .setAction(ACTION_OPEN_ADB_SETUP)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        }
    } catch (error: Exception) {
        Log.w("Could not reopen VREC after the backend switch", error)
        RecordingFailureNotice.warn(this, "VREC saved the new connection. Reopen the app to apply it.")
        false
    }

    /** Both actions share the same fail-closed capture and import shutdown. */
    internal fun requestSafeShutdown(nextBackend: ConnectionBackend? = null) {
        if (nextBackend == ConnectionBackend.active || backendRelaunch.pending ||
            !shutdownBusy.compareAndSet(false, true)) return
        val app = applicationContext
        val activeCallMessage = if (nextBackend == null)
            "Recording is active. Finish the call and save its audio before quitting."
        else "Finish the active call and save its recording before switching connections."
        fun recorderIdle() = VrecQuitSafety.idle(
            RecordingService.state.value,
            AdbFallbackNotice.enhancedActive.value || AdbFallbackNotice.enhancedPaused.value,
            CallMonitor.isRecording || CallMonitor.hasLiveCall(),
        )
        if (!recorderIdle()) {
            shutdownBusy.value = false
            RecordingFailureNotice.warn(app, activeCallMessage)
            return
        }
        // The switch survives orientation changes and navigation during shutdown.
        shutdownScope.launch {
            try {
                AdbPrivilegedApiHelper.pauseStartsForShutdown()
                if (!recorderIdle()) {
                    RecordingFailureNotice.warn(app, activeCallMessage)
                    return@launch
                }
                val recordingWasEnabled = Prefs.recordingEnabled(app)
                // A failed probe is unknown, not evidence of a stopped recorder.
                val helperWasReady = ExperimentalCaptureDaemon.ready.value
                val helperConnected = ExperimentalCaptureDaemon.probe(app)
                val stopped = if (!helperConnected) {
                    VrecQuitSafety.canQuitWithoutHelper(
                        ExperimentalRecording.recoveryAuthorization(app).allowed, helperWasReady)
                } else {
                    var confirmed = false
                    try {
                        Prefs.setRecordingEnabled(app, false)
                        confirmed = VrecQuitSafety.sequence(
                            stopCapture = { ExperimentalCaptureDaemon.setMode(app, false) },
                            importCompleted = { ExperimentalCaptureDaemon.collect(app).isSuccess },
                            // A successful batch can contain failed files. Verify no
                            // shell originals are still waiting before requesting exit.
                            noPendingRecordings = { ExperimentalCaptureDaemon.pending(app).isEmpty() },
                            quitHelper = {
                                ExperimentalCaptureDaemon.quit(app) == ExperimentalCaptureDaemon.QuitResult.STOPPED
                            },
                        )
                        confirmed
                    } finally {
                        if (!confirmed) {
                            Prefs.setRecordingEnabled(app, recordingWasEnabled)
                            if (recordingWasEnabled) ExperimentalCaptureDaemon.setMode(app, true)
                        }
                    }
                }
                if (!stopped) {
                    RecordingFailureNotice.warn(app,
                        "Safe shutdown was not confirmed. VREC kept the current connection so recordings can be recovered.")
                    return@launch
                }
                com.vrec.app.recording.RecordingPlaybackService.send(
                    app, com.vrec.app.recording.RecordingPlaybackService.ACTION_STOP)
                com.vrec.app.recording.RecordingCleanupWorker.cancel(app)
                com.vrec.app.transcript.Transcripts.rest(app)
                LiveUpdater.controller.cancel()
                RecordingFailureNotice.dismiss(app)
                com.vrec.app.experimental.adb.AdbLifecycle.quit(app)
                if (nextBackend == null) {
                    (resumedActivity?.get() ?: this@MainActivity).finishAndRemoveTask()
                } else if (!VrecQuitSafety.finishBackendSwitch(
                        recordingWasEnabled = recordingWasEnabled,
                        activateBackend = { ConnectionBackend.activateAfterQuit(app, nextBackend) },
                        restoreRecordingPreference = { Prefs.setRecordingEnabled(app, true) },
                        relaunch = {
                            Log.i("Recorder backend changed to ${nextBackend.title}")
                            backendRelaunch.request()
                            resumedActivity?.get()?.dispatchBackendRelaunch()
                        },
                    )) {
                    RecordingFailureNotice.warn(app, "Could not save the connection choice. Reopen VREC to retry.")
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("Recorder shutdown or relaunch failed", error)
                RecordingFailureNotice.warn(app,
                    "Could not complete the recorder shutdown or reopen VREC. Check the connection status.")
            } finally {
                if (!com.vrec.app.experimental.adb.AdbLifecycle.quitting) {
                    AdbPrivilegedApiHelper.resumeStarts()
                }
                shutdownBusy.value = false
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun App(openAdbSetup: Boolean, onAdbSetupHandled: () -> Unit) {
    var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
    // Keep Settings subsection state at the navigation level, so both system
    // Back and the app-bar arrow can return to the Settings overview.
    var settingsSection by rememberSaveable { mutableStateOf<SettingsDestination?>(null) }
    val quitContext = LocalContext.current
    val activity = quitContext as? MainActivity
    val quitting by MainActivity.shuttingDown.collectAsState()
    var needsBackendChoice by remember { mutableStateOf(ConnectionBackend.needsInitialChoice(quitContext)) }

    if (needsBackendChoice) {
        com.vrec.app.ui.InitialConnectionChoice { selection ->
            if (ConnectionBackend.confirmInitial(quitContext, selection)) {
                needsBackendChoice = false
                if (selection == ConnectionBackend.ADB) {
                    (quitContext as? MainActivity)?.requestAdbNetworkAccess()
                } else {
                    screen = Screen.SETTINGS
                    settingsSection = SettingsDestination.CONNECTION
                    com.vrec.app.experimental.adb.ShizukuPermissionSetup.resumeAuthorizedSetup(quitContext)
                }
                com.vrec.app.experimental.adb.AdbLifecycle.startBackground(quitContext.applicationContext)
            } else {
                RecordingFailureNotice.warn(quitContext, "Could not save the connection choice. Try again.")
            }
        }
        return
    }

    LaunchedEffect(openAdbSetup) {
        if (openAdbSetup) {
            screen = Screen.SETTINGS
            settingsSection = SettingsDestination.CONNECTION
            onAdbSetupHandled()
        }
    }

    fun navigateTo(destination: Screen) {
        screen = destination
        settingsSection = null
    }

    fun navigateBack() {
        when {
            screen == Screen.SETTINGS && settingsSection != null -> settingsSection = null
            else -> navigateTo(Screen.HOME)
        }
    }

    // System Back and the header Up action use the same route.
    BackHandler(enabled = screen != Screen.HOME) { navigateBack() }

    val (title, pageIcon) = when (screen) {
        Screen.HOME -> "Home" to Icons.Rounded.Home
        Screen.RECORDINGS -> "Recordings" to Icons.Rounded.Folder
        Screen.SETTINGS -> (settingsSection?.title ?: "Settings") to
            (settingsSection?.icon ?: Icons.Rounded.Settings)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
        topBar = {
            VrecBrandHeader(
                title = title,
                icon = pageIcon,
                onUp = if (screen != Screen.HOME) ({ navigateBack() }) else null,
            )
        },
        bottomBar = {
            val recordingState by RecordingService.state.collectAsState()
            val shellActive by AdbFallbackNotice.enhancedActive.collectAsState()
            val updateStatus by LiveUpdater.controller.status.collectAsState()
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                tonalElevation = 0.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.navigationBarsPadding()) {
                    if (screen != Screen.HOME &&
                        (recordingState !is RecordingService.State.Idle || shellActive)) {
                        VrecRecordingMiniBar(recordingState) { navigateTo(Screen.HOME) }
                    }
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                    )
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        tonalElevation = 0.dp,
                    ) {
                        listOf(
                            Triple(Screen.HOME, "Home", Icons.Rounded.Home),
                            Triple(Screen.RECORDINGS, "Recordings", Icons.Rounded.Folder),
                            Triple(Screen.SETTINGS, "Settings", Icons.Rounded.Settings),
                        ).forEach { (destination, label, icon) ->
                            NavigationBarItem(
                                selected = screen == destination,
                                onClick = { navigateTo(destination) },
                                icon = {
                                    if (destination == Screen.SETTINGS) {
                                        dev.n2k02.updater.N2K02UpdateBadgedIcon(updateStatus) {
                                            Icon(icon, contentDescription = "Settings")
                                        }
                                    } else Icon(icon, contentDescription = null)
                                },
                                label = { Text(label) },
                                alwaysShowLabel = true,
                            )
                        }
                        NavigationBarItem(
                            selected = false,
                            onClick = { activity?.requestSafeShutdown() },
                            enabled = !quitting,
                            icon = { Icon(Icons.Rounded.PowerSettingsNew, contentDescription = "Quit") },
                            label = { Text("Quit") },
                            alwaysShowLabel = true,
                        )
                    }
                }
            }
        },
    ) { padding ->
        Surface(
            Modifier.fillMaxSize().padding(padding),
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
        ) {
            when (screen) {
                Screen.HOME -> HomeScreen(
                    onOpenRecordings = { navigateTo(Screen.RECORDINGS) },
                    onManageConnection = {
                        navigateTo(Screen.SETTINGS)
                        settingsSection = SettingsDestination.CONNECTION
                    },
                )
                Screen.RECORDINGS -> androidx.compose.foundation.layout.Box(
                    Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp),
                ) { RecordingsList() }
                Screen.SETTINGS -> when (settingsSection) {
                    SettingsDestination.UPDATES -> UpdateScreen()
                    SettingsDestination.BACKUP -> RecordingBackupPage()
                    else -> SettingsScreen(
                        section = settingsSection,
                        onSectionChange = { settingsSection = it },
                        switchingBackend = quitting,
                        onBackendChoice = { activity?.requestSafeShutdown(it) },
                    )
                }
            }
        }
    }
}

/** mRadio-style header: one page icon/title on the left, app mark on the right. */
@Composable
private fun VrecBrandHeader(title: String, icon: ImageVector, onUp: (() -> Unit)?) {
    Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
        Row(
            modifier = Modifier.fillMaxWidth().statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(Modifier.weight(1f),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onUp != null) {
                    IconButton(onClick = onUp, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Navigate up")
                    }
                }
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp))
                Text(title, style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AndroidView(
                    factory = { ctx ->
                        android.widget.ImageView(ctx).apply {
                            setImageDrawable(ctx.packageManager.getApplicationIcon(ctx.packageName))
                            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                            contentDescription = null
                        }
                    },
                    modifier = Modifier.size(28.dp),
                )
                Text("VRec", style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/** Animated indicator shown only while a recording is actually active. */
@Composable
private fun BlinkingRecordingDot(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "Recording indicator")
    val opacity by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "Recording dot blink",
    )
    Box(
        modifier = modifier.size(10.dp).alpha(opacity)
            .background(Color(0xFFE53935), CircleShape),
    )
}

/** Mini transport shared with the live Home card; no redundant "tap to view" text. */
@Composable
private fun VrecRecordingMiniBar(state: RecordingService.State, onOpen: () -> Unit) {
    val shellActive by AdbFallbackNotice.enhancedActive.collectAsState()
    val shellPaused by AdbFallbackNotice.enhancedPaused.collectAsState()
    val details = rememberLiveRecordingDisplay()
    val status = when {
        shellPaused || state is RecordingService.State.Paused -> "Recording paused"
        shellActive || state is RecordingService.State.Recording -> "Recording now"
        state is RecordingService.State.Starting -> "Starting recording"
        state is RecordingService.State.Stopping -> "Saving recording"
        else -> "Recording"
    }
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = HomePanelStyle.color(highlight = shellActive),
        border = HomePanelStyle.border(highlight = shellActive),
        shadowElevation = 2.dp,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                if ((shellActive && !shellPaused) ||
                    state is RecordingService.State.Recording) BlinkingRecordingDot()
                else Icon(Icons.Rounded.Mic, contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                Column(Modifier.weight(1f).clickable(onClick = onOpen),
                    verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(status, style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        LiveRecordingSourceIcon(details.info)
                        Text("${details.info.caller} · ${details.info.source}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Text(details.duration, style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary)
            }
            LiveRecordingActions(
                state = state,
                shellActive = shellActive,
                compact = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun HomeScreen(onOpenRecordings: () -> Unit, onManageConnection: () -> Unit) {
    val context = LocalContext.current
    val libraryRevision by RecordingStore.revision.collectAsState()
    val libraryStats by produceState<Result<RecordingLibraryStats>?>(null, context, libraryRevision) {
        value = withContext(Dispatchers.IO) {
            runCatching { RecordingLibraryStats.from(RecordingStore.list(context)) }
        }
    }
    val backend = ConnectionBackend.active
    val ready = rememberReadiness()
    val recState by RecordingService.state.collectAsState()
    val enhancedActive by AdbFallbackNotice.enhancedActive.collectAsState()
    val enhancedPaused by AdbFallbackNotice.enhancedPaused.collectAsState()
    val manualCallAvailable by CallMonitor.manualCallAvailable.collectAsState()
    val recordingWarning by RecordingFailureNotice.warning.collectAsState()
    val foregroundBusy by AdbForegroundSetup.busy.collectAsState()
    val middlewareBusy by LocalAdbMiddleware.busy.collectAsState()
    val connection by ExperimentalRecording.status.collectAsState()
    val wireless by LocalWirelessAdb.status.collectAsState()
    val helperState by AdbPrivilegedApiHelper.state.collectAsState()
    val shizuku = if (backend == ConnectionBackend.SHIZUKU) rememberShizukuStatus(resumeSetup = true) else null
    var recordingEnabled by remember { mutableStateOf(Prefs.recordingEnabled(context)) }
    val busy = foregroundBusy || middlewareBusy || connection.busy ||
        helperState == AdbPrivilegedApiHelper.State.STARTING || (backend == ConnectionBackend.ADB &&
        wireless.phase in setOf(LocalWirelessAdb.Phase.PAIRING, LocalWirelessAdb.Phase.CONNECTING,
            LocalWirelessAdb.Phase.SWITCHING, LocalWirelessAdb.Phase.VERIFYING_TCP))

    val status = HomeRecorderPresentation.resolve(
        enabled = recordingEnabled,
        ready = ready,
        paused = recState is RecordingService.State.Paused || enhancedPaused,
        recording = recState is RecordingService.State.Recording || enhancedActive,
        starting = recState is RecordingService.State.Starting,
        saving = recState is RecordingService.State.Stopping,
        setupInProgress = busy,
    )
    val cta = when {
        busy -> null
        status.captureActive -> null
        ready -> "Connection details"
        shizuku?.serverOnline == true && !shizuku.permissionGranted -> "Grant Shizuku access"
        helperState == AdbPrivilegedApiHelper.State.ERROR -> "Repair connection"
        else -> "Set up connection"
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        RecordingMasterCard(
            state = recState,
            shellActive = enhancedActive,
            enabled = recordingEnabled,
            ready = ready,
            status = status,
            backend = backend,
            actionLabel = cta,
            onNextAction = {
                if (shizuku?.serverOnline == true && !shizuku.permissionGranted)
                    ShizukuPermissionSetup.request(context)
                else onManageConnection()
            },
            onEnabledChange = { enabled ->
                CallMonitor.setRecordingEnabled(context, enabled)
                recordingEnabled = enabled
            },
        )
        if (enhancedActive) {
            RecordingNowCard(recState)
        }
        if (manualCallAvailable && recordingEnabled && ready && !enhancedActive &&
            recState is RecordingService.State.Idle) {
            ManualRecordingCard(
                state = recState,
                enabled = recordingEnabled,
                ready = ready,
                shellActive = enhancedActive,
                callAvailable = manualCallAvailable,
            )
        }
        recordingWarning?.let { warning ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = HomePanelStyle.color(),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.65f)),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Recording warning", style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
                    Text(warning, style = MaterialTheme.typography.bodyMedium)
                    androidx.compose.material3.TextButton(
                        onClick = { RecordingFailureNotice.dismiss(context) }
                    ) { Text("Dismiss warning") }
                }
            }
        }
        Card(
            modifier = Modifier.fillMaxWidth(),
            onClick = onOpenRecordings,
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = HomePanelStyle.color()),
            border = HomePanelStyle.border(),
        ) {
            N2K02DashboardSectionHeader(
                title = "Recordings",
                subtitle = "Play, organize, and share saved calls",
                icon = Icons.Rounded.Folder,
                modifier = Modifier.padding(16.dp),
            )
            RecordingLibraryStatBadges(libraryStats)
        }
    }
}

@Composable
private fun RecordingLibraryStatBadges(result: Result<RecordingLibraryStats>?) {
    val stats = result?.getOrNull()
    val context = LocalContext.current
    if (stats == null) {
        Text(
            if (result == null) "Loading statistics…" else "Statistics unavailable",
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        N2K02DashboardMetricGrid(
            items = listOf(
                N2K02DashboardMetricItem("Saved", stats.count.toString(), Icons.Rounded.Folder),
                N2K02DashboardMetricItem(
                    if (stats.hasUnknownDuration) "Known time" else "Total time",
                    stats.durationLabel(), Icons.Rounded.AccessTime,
                ),
            ),
            preferredColumns = 2,
            compact = true,
        )
        N2K02DashboardMetric(
            label = "Audio",
            value = android.text.format.Formatter.formatShortFileSize(context, stats.audioBytes),
            icon = Icons.Rounded.Storage,
            modifier = Modifier.fillMaxWidth(),
            compact = true,
        )
    }
}

/** User choice, verified readiness, and actual recording state are distinct. */
@Composable
private fun RecordingMasterCard(
    state: RecordingService.State,
    shellActive: Boolean,
    enabled: Boolean,
    ready: Boolean,
    status: HomeRecorderPresentation.State,
    backend: ConnectionBackend,
    actionLabel: String?,
    onNextAction: () -> Unit,
    onEnabledChange: (Boolean) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = HomePanelStyle.color(highlight = ready && enabled),
        border = HomePanelStyle.border(highlight = ready && enabled),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            N2K02DashboardSectionHeader(
                title = "Call recording",
                subtitle = status.label,
                icon = Icons.Rounded.Mic,
                tone = when {
                    status.captureActive -> N2K02DashboardTone.GOOD
                    !enabled -> N2K02DashboardTone.NEUTRAL
                    ready -> N2K02DashboardTone.GOOD
                    else -> N2K02DashboardTone.WARN
                },
                trailingAction = {
                    Switch(
                        checked = enabled,
                        onCheckedChange = onEnabledChange,
                        enabled = RecordingTransportPresentation.canChangeMasterToggle(state, shellActive),
                        modifier = Modifier.semantics { contentDescription = "Enable call recording" },
                    )
                },
            )
            N2K02DashboardStatusChip(
                text = "${backend.title} · ${if (ready) "Ready" else "Not ready"}",
                tone = if (ready) N2K02DashboardTone.GOOD else N2K02DashboardTone.WARN,
            )
            if (actionLabel != null) {
                if (ready) {
                    androidx.compose.material3.TextButton(onClick = onNextAction) { Text(actionLabel) }
                } else {
                    FilledTonalButton(onClick = onNextAction) { Text(actionLabel) }
                }
            }
        }
    }
}

/** Visible, call-scoped manual capture entry point; shell STARTED owns live UI. */
@Composable
private fun ManualRecordingCard(
    state: RecordingService.State,
    enabled: Boolean,
    ready: Boolean,
    shellActive: Boolean,
    callAvailable: Boolean,
) {
    val context = LocalContext.current
    val canStart = enabled && ready && callAvailable && !shellActive &&
        state is RecordingService.State.Idle
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = HomePanelStyle.color(),
        border = HomePanelStyle.border(),
        shadowElevation = 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Rounded.Mic, contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text("Record manually", style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold)
                Text(
                    when {
                        shellActive -> "Recording in progress"
                        !enabled -> "Enable global recording first"
                        !ready -> "Recording helper not ready"
                        !callAvailable -> "Available during a call"
                        else -> "Record this call"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FilledTonalButton(
                onClick = { CallMonitor.manualStart(context) },
                enabled = canStart,
            ) {
                Icon(Icons.Rounded.Mic, contentDescription = null,
                    modifier = Modifier.size(16.dp))
                androidx.compose.foundation.layout.Spacer(Modifier.size(5.dp))
                Text(if (CallMonitor.canRecordAgain()) "Again" else "Record")
            }
        }
    }
}

/** Live capture: caller/app/direction and authenticated shell controls replace the dead meter. */
@Composable
private fun RecordingNowCard(state: RecordingService.State) {
    val shellActive by AdbFallbackNotice.enhancedActive.collectAsState()
    val shellPaused by AdbFallbackNotice.enhancedPaused.collectAsState()
    val details = rememberLiveRecordingDisplay()
    val paused = state is RecordingService.State.Paused || shellPaused
    val status = if (paused) "Recording paused" else "Recording in progress"
    Card(
        colors = CardDefaults.cardColors(containerColor = HomePanelStyle.color(highlight = true)),
        border = HomePanelStyle.border(highlight = true),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                if (paused) Icon(Icons.Rounded.Mic, contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp))
                else BlinkingRecordingDot()
                Text(status, color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text(details.duration, style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary)
            }
            Text(details.info.caller, style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                LiveRecordingSourceIcon(details.info)
                Text(details.info.source, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                val direction = when (details.info.direction) {
                    com.vrec.app.recording.CallDirection.INCOMING -> "↓ Incoming"
                    com.vrec.app.recording.CallDirection.OUTGOING -> "↑ Outgoing"
                    else -> ""
                }
                if (direction.isNotEmpty()) {
                    Text(direction, style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary)
                }
            }
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            LiveRecordingActions(
                state = state,
                shellActive = shellActive,
                compact = false,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** Readiness depends on the capture method; ADB shell capture does not need app microphone access. */
fun isReady(context: Context): Boolean {
    val phone = context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) ==
        PackageManager.PERMISSION_GRANTED
    return phone && ExperimentalCaptureDaemon.ready.value &&
        AdbPrivilegedApiHelper.state.value == AdbPrivilegedApiHelper.State.RUNNING
}
