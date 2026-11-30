package com.vrec.app.ui

import android.content.Intent
import android.app.Activity
import android.Manifest
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.RadioButton
import androidx.compose.ui.text.style.TextOverflow
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import android.media.MediaPlayer
import android.media.MediaMetadataRetriever
import androidx.compose.material.icons.filled.Edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.text.style.TextAlign
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.vrec.app.calls.CallHistoryResolver
import com.vrec.app.recording.CallDirection
import com.vrec.app.recording.Recording
import com.vrec.app.recording.RecordingStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class RecordingFilter { ALL, INCOMING, OUTGOING, VOIP, FAVORITES, SILENT }
private enum class RecordingSort { NEWEST, OLDEST, LONGEST, LARGEST, NAME }
private enum class TrashRequestKind { ONE, SELECTED, ALL }
private data class TrashRequest(val kind: TrashRequestKind, val targets: List<Recording>)

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun RecordingsList(initialRecordingPath: String? = null) {
    val context = LocalContext.current
    val tick = rememberOnResumeTick()
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableStateOf(0) }
    var contactsPermissionTick by remember { mutableStateOf(0) }
    val contactsAllowed = remember(tick, contactsPermissionTick) {
        context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
    }
    val callLogAllowed = remember(tick, contactsPermissionTick) {
        context.checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED
    }
    val contactsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        contactsPermissionTick++
        refresh++
    }
    val storeRevision by RecordingStore.revision.collectAsState()
    LaunchedEffect(tick) {
        withContext(Dispatchers.IO) {
            val cleaned = RecordingStore.cleanOldSaved(context)
            RecordingStore.purgeTrash(context)
            if (cleaned > 0) RecordingStore.notifySaved()
        }
    }
    var loadedRecordings by remember(context) { mutableStateOf<List<Recording>?>(null) }
    LaunchedEffect(context, tick, refresh, storeRevision) {
        loadedRecordings = withContext(Dispatchers.IO) { RecordingStore.list(context) }
    }
    val recordings = loadedRecordings.orEmpty()
    LaunchedEffect(loadedRecordings) {
        val entries = loadedRecordings ?: return@LaunchedEffect
        withContext(Dispatchers.IO) {
            com.vrec.app.recording.RecordingWaveformWorker.scheduleMissing(
                context.applicationContext, entries
            )
        }
    }
    var showTrash by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = showTrash) { showTrash = false }
    var libraryMutationBusy by remember { mutableStateOf(false) }

    fun <T> mutateLibrary(action: () -> T, onResult: (T) -> Unit) {
        if (libraryMutationBusy) return
        libraryMutationBusy = true
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { runCatching(action) }
                result.onSuccess(onResult).onFailure {
                    Toast.makeText(context, "Could not update recordings. Check storage and retry.", Toast.LENGTH_LONG).show()
                }
            } finally {
                libraryMutationBusy = false
            }
        }
    }

    // Observe identities, not metadata revisions, to avoid an enrichment feedback loop.
    val libraryPaths = remember(loadedRecordings) { loadedRecordings?.map { it.file.absolutePath } }
    // Revisit existing SIM files once the user's call-log grant is available.
    // The Android call log may be populated after an audio recording is finalized.
    LaunchedEffect(tick, callLogAllowed, contactsAllowed, libraryPaths) {
        if (callLogAllowed && loadedRecordings != null) {
            val candidates = recordings.filter {
                (it.direction == CallDirection.INCOMING || it.direction == CallDirection.OUTGOING) &&
                    (it.callFlowDirection.isNullOrBlank() ||
                        it.phoneNumber.isNullOrBlank() || it.contactName.isNullOrBlank())
            }
            val changed = withContext(Dispatchers.IO) {
                var updates = 0
                candidates.forEach { rec ->
                    // A shell _in/_out filename can be wrong if the RINGING
                    // event was missed. Only a unique completed SIM call log
                    // match may correct it; preserve existing manual choices.
                    val recoveredFlow = if (rec.callFlowDirection.isNullOrBlank()) {
                        CallHistoryResolver.recoverDirection(context.applicationContext, rec)?.name
                    } else null
                    val enriched = if (recoveredFlow != null)
                        rec.copy(callFlowDirection = recoveredFlow) else rec
                    val identity = if (rec.phoneNumber.isNullOrBlank() ||
                        rec.contactName.isNullOrBlank()) {
                        CallHistoryResolver.recover(context.applicationContext, enriched)
                    } else null
                    val previousNumber = rec.phoneNumber
                    val matchingIdentity = identity?.takeIf {
                        previousNumber.isNullOrBlank() ||
                            previousNumber.filter(Char::isDigit) ==
                                it.number.orEmpty().filter(Char::isDigit)
                    }
                    // Never silently replace a number manually assigned to a different call.
                    val resolvedName = rec.contactName?.takeIf { it.isNotBlank() }
                        ?: matchingIdentity?.name?.takeIf { it.isNotBlank() }
                    val resolvedNumber = previousNumber?.takeIf { it.isNotBlank() }
                        ?: matchingIdentity?.number?.takeIf { it.isNotBlank() }
                    if (recoveredFlow != null || resolvedNumber != rec.phoneNumber ||
                        resolvedName != rec.contactName) {
                        if (RecordingStore.enrichUnchangedDetails(
                            rec,
                            contactName = resolvedName,
                            phoneNumber = resolvedNumber,
                            callFlowDirection = recoveredFlow ?: rec.callFlowDirection,
                        )) updates++
                    }
                }
                recordings.filter { it.direction == CallDirection.VOIP }.forEach { rec ->
                    val recoveredFlow = CallHistoryResolver.recoverVoipDirection(context.applicationContext, rec)
                    if (recoveredFlow != null && recoveredFlow.name != rec.callFlowDirection &&
                        RecordingStore.enrichUnchangedDetails(rec, callFlowDirection = recoveredFlow.name)
                    ) updates++
                    val numbers = CallHistoryResolver.recoverVoipNumbers(context.applicationContext, rec)
                    if (numbers.any { number -> rec.phoneNumbers.none {
                            it.filter(Char::isDigit) == number.filter(Char::isDigit)
                        } } && RecordingStore.addPhoneNumbers(rec, numbers)) updates++
                }
                updates
            }
            if (changed > 0) refresh++
        }
    }
    var playingPath by remember {
        mutableStateOf<String?>(com.vrec.app.recording.RecordingPlaybackService.currentPath)
    }
    var playbackPaused by remember {
        mutableStateOf(com.vrec.app.recording.RecordingPlaybackService.paused)
    }
    var playbackError by remember { mutableStateOf<String?>(null) }
    var playbackPosition by remember { mutableStateOf(0L) }
    var playbackDuration by remember { mutableStateOf(0L) }
    val player = remember { com.vrec.app.recording.RecordingPlaybackService.player }
    var currentRecording by remember { mutableStateOf<Recording?>(null) }
    var trashRequest by remember { mutableStateOf<TrashRequest?>(null) }
    var overflowOpen by remember { mutableStateOf(false) }
    var consumedInitialPath by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(initialRecordingPath, loadedRecordings) {
        if (initialRecordingPath == null) {
            consumedInitialPath = null
        } else if (initialRecordingPath != consumedInitialPath) {
            // Never substitute a newer or unrelated recording for the guided test candidate.
            recordings.firstOrNull { it.file.absolutePath == initialRecordingPath }?.let {
                currentRecording = it
                consumedInitialPath = initialRecordingPath
                showTrash = false
            }
        }
    }
    var search by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(RecordingFilter.ALL) }
    var sort by rememberSaveable { mutableStateOf(RecordingSort.NEWEST) }
    var sortSheet by remember { mutableStateOf(false) }
    var actionsRecording by remember { mutableStateOf<Recording?>(null) }
    var contactPickerRecording by remember { mutableStateOf<Recording?>(null) }
    val contactPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val target = contactPickerRecording
        contactPickerRecording = null
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && target != null && uri != null) {
            mutateLibrary(action = {
                val selection = runCatching {
                    context.contentResolver.query(uri, arrayOf(
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ), null, null, null)?.use { cursor ->
                        if (cursor.moveToFirst()) cursor.getString(0) to cursor.getString(1) else null
                    }
                }.getOrNull()
                if (selection == null) null
                else {
                    val (name, number) = selection
                    (!name.isNullOrBlank() || !number.isNullOrBlank()) &&
                        RecordingStore.updateContact(target, name?.takeIf { it.isNotBlank() },
                            number?.takeIf { it.isNotBlank() })
                }
            }, onResult = { saved ->
                when (saved) {
                    true -> {
                        refresh++
                        Toast.makeText(context, "Recording contact updated", Toast.LENGTH_SHORT).show()
                    }
                    false -> Toast.makeText(context, "Could not save contact details. Check storage.", Toast.LENGTH_LONG).show()
                    null -> Toast.makeText(context, "Could not read that contact", Toast.LENGTH_SHORT).show()
                }
            })
        }
    }
    var selectionMode by rememberSaveable { mutableStateOf(false) }
    var selectedPaths by remember { mutableStateOf(setOf<String>()) }
    var speed by rememberSaveable { mutableStateOf(1f) }
    val totalBytes = remember(loadedRecordings) { recordings.sumOf { it.sizeBytes } }

    val visibleRecordings = remember(loadedRecordings, search, filter, sort) {
        val q = search.trim()
        recordings.filter { rec ->
            val textMatch = q.isEmpty() || listOfNotNull(
                rec.peer, rec.phoneNumber, rec.contactName, rec.latestCallName,
                rec.callNameHistory.joinToString(" "), rec.phoneNumbers.joinToString(" "), rec.countryCode, rec.simLabel, rec.carrier,
                rec.notes, rec.sourceLabel,
                RecordingListLabels.direction(rec.direction, rec.callFlowDirection), rec.file.name,
                dateFmt.format(Date(rec.startedAt))
            ).any { it.contains(q, ignoreCase = true) }
            textMatch && when (filter) {
                RecordingFilter.ALL -> true
                RecordingFilter.INCOMING ->
                    RecordingListLabels.flowDirection(rec.direction, rec.callFlowDirection) == CallDirection.INCOMING
                RecordingFilter.OUTGOING ->
                    RecordingListLabels.flowDirection(rec.direction, rec.callFlowDirection) == CallDirection.OUTGOING
                RecordingFilter.VOIP -> rec.direction == CallDirection.VOIP
                RecordingFilter.FAVORITES -> rec.favorite
                RecordingFilter.SILENT -> rec.silent
            }
        }.let { list ->
            when (sort) {
                RecordingSort.NEWEST -> list.sortedByDescending { it.startedAt }
                RecordingSort.OLDEST -> list.sortedBy { it.startedAt }
                RecordingSort.LONGEST -> list.sortedByDescending { it.durationMs }
                RecordingSort.LARGEST -> list.sortedByDescending { it.sizeBytes }
                RecordingSort.NAME -> list.sortedBy { it.displayName.lowercase(Locale.getDefault()) }
            }
        }
    }
    val visiblePaths = remember(visibleRecordings) {
        visibleRecordings.mapTo(mutableSetOf()) { it.file.absolutePath }
    }
    val allVisibleSelected = RecordingLibrarySelection.allVisible(visiblePaths, selectedPaths)
    val selectedVisible = remember(visibleRecordings, selectedPaths) {
        RecordingLibrarySelection.snapshotVisible(visibleRecordings, selectedPaths) { it.file.absolutePath }
    }
    LaunchedEffect(visiblePaths) { selectedPaths = selectedPaths.intersect(visiblePaths) }

    LaunchedEffect(playingPath) {
        while (playingPath != null) {
            playbackPosition = runCatching { player.currentPosition.toLong() }.getOrDefault(0L)
            playbackDuration = runCatching { player.duration.toLong() }.getOrDefault(0L).coerceAtLeast(0L)
            delay(250L)
        }
    }

    // The foreground service owns MediaPlayer listeners even when this page is disposed.
    // Reconcile external headset/notification controls while the page is visible.
    LaunchedEffect(Unit) {
        while (true) {
            val servicePath = com.vrec.app.recording.RecordingPlaybackService.currentPath
            if (servicePath != playingPath) playingPath = servicePath
            playbackPaused = com.vrec.app.recording.RecordingPlaybackService.paused
            delay(300L)
        }
    }

    fun stopPlayback() {
        com.vrec.app.recording.RecordingPlaybackService.send(
            context, com.vrec.app.recording.RecordingPlaybackService.ACTION_STOP)
        runCatching { player.reset() }
        com.vrec.app.recording.RecordingPlaybackService.currentPath = null
        playingPath = null
        playbackPaused = false
        playbackPosition = 0L
        playbackDuration = 0L
    }

    // A changed search/filter must not end background playback. Only actual deletion
    // or an explicit Stop should stop an existing playback session.
    LaunchedEffect(playingPath, libraryPaths) {
        val path = playingPath
        if (path != null && libraryPaths != null && path !in libraryPaths) {
            stopPlayback()
        }
    }

    /** Play / pause / resume, following ShizuCallRecorder's single active-player behaviour. */
    fun togglePlay(rec: Recording) {
        playbackError = null
        if (playingPath == rec.file.absolutePath) {
            runCatching {
                if (playbackPaused) player.start() else player.pause()
                playbackPaused = !playbackPaused
                com.vrec.app.recording.RecordingPlaybackService.paused = playbackPaused
                com.vrec.app.recording.RecordingPlaybackService.send(
                    context, com.vrec.app.recording.RecordingPlaybackService.ACTION_REFRESH)
            }.onFailure {
                stopPlayback()
                playbackError = "Could not resume playback."
            }
        } else {
            runCatching {
                player.reset()
                player.setDataSource(rec.file.absolutePath)
                player.prepare()
                if (Build.VERSION.SDK_INT >= 23) player.playbackParams = player.playbackParams.setSpeed(speed)
                playbackDuration = player.duration.toLong().coerceAtLeast(0L)
                player.start()
                com.vrec.app.recording.RecordingPlaybackService.setRecording(rec)
                com.vrec.app.recording.RecordingPlaybackService.currentPath = rec.file.absolutePath
                com.vrec.app.recording.RecordingPlaybackService.paused = false
                check(com.vrec.app.recording.RecordingPlaybackService.send(
                    context, com.vrec.app.recording.RecordingPlaybackService.ACTION_REFRESH)) {
                    "Playback notification could not be started."
                }
                playingPath = rec.file.absolutePath
                playbackPaused = false
                playbackPosition = 0L
            }.onFailure {
                stopPlayback()
                playbackError = "Could not play this recording. The file may be unavailable or unsupported."
            }
        }
    }

    fun share(rec: Recording) {
        scope.launch {
            val uri = withContext(Dispatchers.IO) {
                runCatching { FileProvider.getUriForFile(context, "${context.packageName}.files", rec.file) }.getOrNull()
            }
            if (uri == null) {
                Toast.makeText(context, "Could not share recording.", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val intent = Intent(Intent.ACTION_SEND).setType(if (rec.file.extension.equals("ogg", true)) "audio/ogg" else "audio/mp4")
                .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            runCatching { context.startActivity(Intent.createChooser(intent, "Share recording").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    fun shareDetails(rec: Recording) {
        scope.launch {
            val details = withContext(Dispatchers.IO) { RecordingStore.exportDetails(rec) }
            val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, "VREC recording details")
                .putExtra(Intent.EXTRA_TEXT, details)
            runCatching { context.startActivity(Intent.createChooser(intent, "Export recording details").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    if (showTrash) {
        RecentlyDeletedRecordings(onBack = { showTrash = false })
        return
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                androidx.compose.material3.SuggestionChip(
                    onClick = { refresh++ },
                    label = { Text(if (loadedRecordings == null) "Loading…" else "${recordings.size} saved") },
                    icon = { Icon(Icons.Filled.FolderOpen, contentDescription = null,
                        modifier = Modifier.size(18.dp)) },
                )
                if (loadedRecordings != null) {
                    androidx.compose.material3.SuggestionChip(
                        onClick = { refresh++ },
                        label = { Text(formatSize(totalBytes)) },
                    )
                }
            }
            IconButton(onClick = { refresh++ }, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Filled.Refresh, contentDescription = "Refresh recordings")
            }
            Box {
                IconButton(onClick = { overflowOpen = true }, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "More recording options")
                }
                DropdownMenu(expanded = overflowOpen, onDismissRequest = { overflowOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Recently Deleted") },
                        onClick = {
                            overflowOpen = false
                            selectionMode = false
                            selectedPaths = emptySet()
                            showTrash = true
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Delete all recordings", color = MaterialTheme.colorScheme.error) },
                        enabled = recordings.isNotEmpty() && !libraryMutationBusy,
                        onClick = {
                            overflowOpen = false
                            // Explicitly covers the entire saved library, not the current filter.
                            trashRequest = TrashRequest(TrashRequestKind.ALL,
                                RecordingLibrarySelection.snapshotAll(recordings))
                        },
                    )
                }
            }
        }
        if ((!contactsAllowed || !callLogAllowed) && recordings.any {
                it.direction == CallDirection.INCOMING || it.direction == CallDirection.OUTGOING
            }) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        if (!callLogAllowed)
                            "Call history access helps recover missing SIM caller numbers."
                        else
                            "Allow Contacts to show saved names for recovered numbers.",
                        modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                    )
                    TextButton(onClick = {
                        contactsLauncher.launch(
                            if (!callLogAllowed) Manifest.permission.READ_CALL_LOG
                            else Manifest.permission.READ_CONTACTS,
                        )
                    }) {
                        Text("Allow")
                    }
                }
            }
        }
        playbackError?.let { message ->
            Card(shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Row(Modifier.fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(message, Modifier.weight(1f),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodyMedium)
                    IconButton(onClick = { playbackError = null }) {
                        Icon(Icons.Filled.Close, contentDescription = "Dismiss playback error")
                    }
                }
            }
        }

    if (recordings.isNotEmpty()) {
        OutlinedTextField(value = search, onValueChange = {
            if (search != it) selectedPaths = emptySet()
            search = it
        }, modifier = Modifier.fillMaxWidth(),
            singleLine = true, shape = RoundedCornerShape(24.dp),
            label = { Text("Search caller, number, note…") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (search.isNotEmpty()) IconButton(onClick = { search = ""; selectedPaths = emptySet() }) {
                    Icon(Icons.Filled.Close, contentDescription = "Clear search")
                }
            })
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RecordingFilter.entries.forEach { option ->
                FilterChip(
                    selected = filter == option,
                    onClick = {
                        if (filter != option) selectedPaths = emptySet()
                        filter = option
                    },
                    label = { Text(filterLabel(option)) },
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(onClick = { sortSheet = true }, shape = RoundedCornerShape(20.dp)) {
                Icon(Icons.Filled.Sort, contentDescription = null)
                Text("  ${sortLabel(sort)}")
            }
            androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
            TextButton(onClick = {
                if (!selectionMode) stopPlayback()
                selectionMode = !selectionMode
                selectedPaths = emptySet()
            }) { Text(if (selectionMode) "Done" else "Select") }
        }
        if (selectionMode) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    enabled = visiblePaths.isNotEmpty() && !libraryMutationBusy,
                    onClick = {
                        selectedPaths = RecordingLibrarySelection.toggleVisible(visiblePaths, selectedPaths)
                    },
                ) { Text(if (allVisibleSelected) "Deselect all" else "Select all") }
                androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = { trashRequest = TrashRequest(TrashRequestKind.SELECTED, selectedVisible) },
                    enabled = selectedVisible.isNotEmpty() && !libraryMutationBusy,
                ) {
                    Text("Delete selected (${selectedVisible.size})", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }

    when {
        loadedRecordings == null -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        recordings.isEmpty() -> {
            // Keep the count and Refresh at the top, but center the empty state
            // within the remaining available height rather than under the header.
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Card(shape = RoundedCornerShape(28.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.FolderOpen, contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
                        Text("No recordings yet", style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center)
                        Text("New recordings will appear here.",
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        visibleRecordings.isEmpty() -> Text("No recordings match this search or filter.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        else -> LazyColumn(modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(visibleRecordings, key = { it.file.absolutePath }) { rec ->
                val active = playingPath == rec.file.absolutePath
                RecordingRow(rec = rec, active = active, playing = active && !playbackPaused,
                    progress = if (active && playbackDuration > 0L) (playbackPosition.toFloat() / playbackDuration).coerceIn(0f, 1f) else 0f,
                    positionMs = if (active) playbackPosition else 0L,
                    durationMs = if (active && playbackDuration > 0L) playbackDuration else rec.durationMs,
                    selected = rec.file.absolutePath in selectedPaths, selectionMode = selectionMode,
                    onSelect = {
                        selectedPaths = if (rec.file.absolutePath in selectedPaths) selectedPaths - rec.file.absolutePath
                            else selectedPaths + rec.file.absolutePath
                    }, onOpen = { currentRecording = rec }, onPlay = { togglePlay(rec) },
                    onSeek = { value -> if (active) runCatching {
                        player.seekTo((value * playbackDuration).toInt().coerceAtLeast(0))
                        playbackPosition = (value * playbackDuration).toLong()
                    } },
                    onStop = { if (active) stopPlayback() },
                    onShare = { share(rec) }, onActions = { actionsRecording = rec })
            }
        }
    }

    if (sortSheet) {
        ModalBottomSheet(onDismissRequest = { sortSheet = false },
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text("Sort recordings", style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold)
                RecordingSort.entries.forEach { item ->
                    ListItem(headlineContent = { Text(sortLabel(item)) },
                        trailingContent = { RadioButton(selected = sort == item, onClick = null) },
                        modifier = Modifier.clip(RoundedCornerShape(18.dp)).clickable {
                            sort = item; sortSheet = false
                        })
                }
            }
        }
    }
    actionsRecording?.let { rec ->
        ModalBottomSheet(onDismissRequest = { actionsRecording = null },
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text("Recording actions", style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold)
                val callApp = rememberCallAppName(rec.sourcePackage)
                Text(RecordingListLabels.contact(
                    rec.latestCallName ?: rec.contactName, null, rec.peer, rec.phoneNumber, rec.file.name,
                    direction = RecordingListLabels.flowDirection(rec.direction, rec.callFlowDirection),
                    source = callApp ?: if (rec.direction == CallDirection.VOIP) "VoIP" else "SIM",
                    mediaType = rec.callMediaType,
                ), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                ListItem(headlineContent = { Text("Choose contact") },
                    supportingContent = { Text("Assign a saved name and number to this recording") },
                    leadingContent = { Icon(Icons.Filled.Edit, contentDescription = null) },
                    modifier = Modifier.clip(RoundedCornerShape(18.dp)).clickable {
                        actionsRecording = null
                        contactPickerRecording = rec
                        runCatching {
                            contactPicker.launch(Intent(Intent.ACTION_PICK).apply {
                                type = ContactsContract.CommonDataKinds.Phone.CONTENT_TYPE
                            })
                        }.onFailure {
                            contactPickerRecording = null
                            Toast.makeText(context, "Contacts picker unavailable", Toast.LENGTH_SHORT).show()
                        }
                    })
                ListItem(headlineContent = { Text("Recording details") },
                    leadingContent = { Icon(Icons.Filled.Info, contentDescription = null) },
                    modifier = Modifier.clip(RoundedCornerShape(18.dp)).clickable {
                        actionsRecording = null; currentRecording = rec
                    })
                ListItem(headlineContent = { Text(if (rec.favorite) "Remove favorite" else "Add to favorites") },
                    leadingContent = { Icon(if (rec.favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                        contentDescription = null) },
                    modifier = Modifier.clip(RoundedCornerShape(18.dp)).clickable {
                        actionsRecording = null
                        mutateLibrary(action = { RecordingStore.updateFavorite(rec, !rec.favorite) },
                            onResult = { saved ->
                                if (saved) refresh++
                                else Toast.makeText(context, "Could not update favorite. Check storage.", Toast.LENGTH_LONG).show()
                            })
                    })
                ListItem(headlineContent = { Text("Share audio") },
                    leadingContent = { Icon(Icons.Filled.Share, contentDescription = null) },
                    modifier = Modifier.clip(RoundedCornerShape(18.dp)).clickable {
                        actionsRecording = null; share(rec)
                    })
                ListItem(headlineContent = { Text("Delete recording") },
                    leadingContent = { Icon(Icons.Filled.Delete, contentDescription = null,
                        tint = MaterialTheme.colorScheme.error) },
                    modifier = Modifier.clip(RoundedCornerShape(18.dp)).clickable {
                        if (!libraryMutationBusy) {
                            actionsRecording = null
                            trashRequest = TrashRequest(TrashRequestKind.ONE, listOf(rec))
                        }
                    })
            }
        }
    }

    currentRecording?.let { rec ->
        RecordingDetailsDialog(rec = recordings.firstOrNull { it.file == rec.file } ?: rec,
            playing = playingPath == rec.file.absolutePath && !playbackPaused,
            active = playingPath == rec.file.absolutePath, speed = speed,
            positionMs = if (playingPath == rec.file.absolutePath) playbackPosition else 0L,
            playbackDurationMs = if (playingPath == rec.file.absolutePath) playbackDuration else rec.durationMs,
            onSeek = { ms -> if (playingPath == rec.file.absolutePath) runCatching { player.seekTo(ms.toInt()); playbackPosition = ms } },
            onStop = { stopPlayback() },
            onDismiss = { currentRecording = null },
            onSave = { notes, favorite, name, number, country, sim, carrier, flow ->
                mutateLibrary(
                    action = { RecordingStore.updateDetails(rec, notes, favorite, name, number, country, sim, carrier, flow) },
                    onResult = { saved ->
                        if (saved) {
                            refresh++
                            if (currentRecording?.file == rec.file) currentRecording = null
                        } else {
                            Toast.makeText(context, "Could not save details. Check free storage and retry.", Toast.LENGTH_LONG).show()
                        }
                    },
                )
            },
            onPlay = { togglePlay(rec) },
            onSpeed = {
                speed = when (speed) { 1f -> 1.25f; 1.25f -> 1.5f; 1.5f -> 2f; else -> 1f }
                if (playingPath == rec.file.absolutePath && Build.VERSION.SDK_INT >= 23) {
                    runCatching { player.playbackParams = player.playbackParams.setSpeed(speed) }
                }
            },
            onBookmark = {
                val position = if (playingPath == rec.file.absolutePath) runCatching { player.currentPosition.toLong() }.getOrDefault(0L) else 0L
                mutateLibrary(action = { RecordingStore.addBookmark(rec, position) },
                    onResult = { saved ->
                        if (saved) refresh++
                        else Toast.makeText(context, "Could not save bookmark. Check storage.", Toast.LENGTH_LONG).show()
                    })
            },
            onShareAudio = { share(rec) }, onExportDetails = { shareDetails(rec) },
        )
    }

    trashRequest?.let { request ->
        val count = request.targets.size
        val title = when (request.kind) {
            TrashRequestKind.ALL -> "Delete all recordings?"
            TrashRequestKind.SELECTED -> "Delete selected recordings?"
            TrashRequestKind.ONE -> "Delete recording?"
        }
        val description = when (request.kind) {
            TrashRequestKind.ALL -> "Move all $count saved recordings to Recently Deleted, including those hidden by filters?"
            TrashRequestKind.SELECTED -> "Move $count selected recordings to Recently Deleted?"
            TrashRequestKind.ONE -> "Move this recording to Recently Deleted?"
        }
        AlertDialog(
            onDismissRequest = { trashRequest = null },
            title = { Text(title) },
            text = { Text("$description You can restore them before the retention period expires.") },
            confirmButton = {
                TextButton(enabled = !libraryMutationBusy, onClick = {
                    val targets = request.targets
                    if (targets.any { it.file.absolutePath == playingPath }) stopPlayback()
                    trashRequest = null
                    selectedPaths = emptySet()
                    selectionMode = false
                    currentRecording = null
                    mutateLibrary(action = { targets.count { !RecordingStore.moveToTrash(context, it) } },
                        onResult = { failures ->
                            if (failures > 0) {
                                Toast.makeText(context, "$failures recording(s) could not be moved to Recently Deleted.", Toast.LENGTH_LONG).show()
                            }
                            refresh++
                        })
                }) { Text("Move to trash", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { trashRequest = null }) { Text("Cancel") } },
        )
    }
    } // end screen layout
}

@Composable
private fun RecentlyDeletedRecordings(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tick = rememberOnResumeTick()
    val revision by RecordingStore.revision.collectAsState()
    var trash by remember(context) { mutableStateOf<List<Recording>?>(null) }
    var pendingDelete by remember { mutableStateOf<Recording?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(context, tick, revision) {
        trash = withContext(Dispatchers.IO) { RecordingStore.trashed(context) }
    }

    fun applyChange(failure: String, change: () -> Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { runCatching(change).getOrDefault(false) }
                if (!saved) Toast.makeText(context, failure, Toast.LENGTH_SHORT).show()
                // Refresh even when a previously displayed item vanished or changed.
                trash = withContext(Dispatchers.IO) { RecordingStore.trashed(context) }
            } finally {
                busy = false
            }
        }
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("Back") }
            Text("Recently Deleted", style = MaterialTheme.typography.titleLarge)
        }
        Text("Deleted recordings are kept until the configured retention period expires.",
            style = MaterialTheme.typography.bodySmall)
        val entries = trash
        when {
            entries == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            entries.isEmpty() -> Text("No recently deleted recordings.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(entries, key = { it.file.absolutePath }) { recording ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(recording.displayName, Modifier.weight(1f), maxLines = 1,
                            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        TextButton(enabled = !busy, onClick = {
                            applyChange("Unable to restore recording") { RecordingStore.restore(context, recording) }
                        }) { Text("Restore") }
                        TextButton(enabled = !busy, onClick = { pendingDelete = recording }) {
                            Text("Delete forever", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { recording ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete permanently?") },
            text = { Text("${recording.displayName} and its details will be erased. This cannot be undone.") },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    pendingDelete = null
                    applyChange("Unable to delete recording") { RecordingStore.deleteTrashed(context, recording) }
                }) { Text("Delete forever", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun RecordingRow(
    rec: Recording, active: Boolean, playing: Boolean, progress: Float, positionMs: Long,
    durationMs: Long, selected: Boolean, selectionMode: Boolean,
    onSelect: () -> Unit, onOpen: () -> Unit, onPlay: () -> Unit,
    onSeek: (Float) -> Unit, onStop: () -> Unit, onShare: () -> Unit, onActions: () -> Unit,
) {
    val context = LocalContext.current
    // Never launch dozens of simultaneous audio decoders while scrolling the list.
    // Decode only the active player, off the UI thread.
    val waveform by produceState<FloatArray?>(
        initialValue = if (active) floatArrayOf() else null,
        rec.file.absolutePath, rec.modifiedAt, active
    ) {
        value = if (active) {
            value = floatArrayOf() // Loading; distinguish from an unsupported file.
            withContext(Dispatchers.IO) {
                com.vrec.app.recording.RecordingWaveform.prepare(context.applicationContext, rec.file)
            }
        } else null
    }
    val callApp = rememberCallAppName(rec.sourcePackage)
    // Older recordings may have a phone number but no saved contact name.
    // Resolve in the background so scrolling never blocks on ContactsProvider.
    val contactFromPhone by produceState<String?>(
        initialValue = null, rec.phoneNumber, rec.contactName,
    ) {
        val number = rec.phoneNumber
        if (rec.originalCallerName.isNullOrBlank() && rec.contactName.isNullOrBlank() && !number.isNullOrBlank()) {
            value = withContext(Dispatchers.IO) {
                com.vrec.app.calls.CallInfo.describe(context.applicationContext, number)
            }
        }
    }
    val callDirection = RecordingListLabels.direction(rec.direction, rec.callFlowDirection)
    val sourceKind = RecordingListLabels.sourceKind(rec.direction, rec.sourcePackage, rec.callType)
    val callSource = RecordingListLabels.source(
        if (sourceKind == RecordingListLabels.SourceKind.APP) CallDirection.VOIP else rec.direction,
        callApp, rec.simSlot, rec.simLabel, rec.carrier,
    )
    val displayedContact = RecordingListLabels.contact(
        rec.latestCallName ?: rec.contactName, contactFromPhone, rec.peer, rec.phoneNumber, rec.file.name,
        direction = RecordingListLabels.flowDirection(rec.direction, rec.callFlowDirection),
        source = callSource,
        mediaType = if (sourceKind == RecordingListLabels.SourceKind.APP)
            rec.callMediaType else null,
    )

    // Deliberately stronger tonal separation from the near-black recordings page.
    // The outline also defines the card when elevation shadows are barely visible.
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = when {
                dark && active -> Color(0xFF303946)
                dark -> Color(0xFF272C34)
                active -> MaterialTheme.colorScheme.secondaryContainer
                else -> MaterialTheme.colorScheme.surfaceContainerHigh
            },
        ),
        border = BorderStroke(
            1.dp,
            if (dark) Color(0xFF596372).copy(alpha = if (active) 0.94f else 0.64f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.70f),
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 15.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (selectionMode) {
                    androidx.compose.material3.Checkbox(checked = selected, onCheckedChange = { onSelect() })
                } else {
                    FilledTonalIconButton(onClick = onPlay) {
                        Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = if (playing) "Pause recording"
                                else if (active) "Resume recording" else "Play recording")
                    }
                }
                Column(Modifier.weight(1f).clickable { if (selectionMode) onSelect() else onOpen() },
                    verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            dateFmt.format(Date(rec.startedAt)),
                            modifier = Modifier.weight(1f, fill = false),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (rec.durationMs > 0L) {
                            Text(
                                "• " + formatDuration(rec.durationMs),
                                maxLines = 1,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    Text(displayedContact, style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (!selectionMode) {
                    IconButton(onClick = onShare) {
                        Icon(Icons.Filled.Share, contentDescription = "Share recording")
                    }
                    IconButton(onClick = onActions) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "Recording actions")
                    }
                }
            }
            RecordingMetadataBadges(
                kind = sourceKind,
                sourcePackage = rec.sourcePackage,
                sourceLabel = callSource,
                directionLabel = callDirection,
                fileSize = formatSize(rec.sizeBytes),
                callMediaType = rec.callMediaType,
            )
            if (active && !selectionMode) {
                // A single compact scrubber: waveform replaces the redundant slider.
                // Tapping anywhere on the bars seeks to the matching position.
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val peaks = waveform
                    if (peaks != null && peaks.isNotEmpty()) {
                        val playedColor = MaterialTheme.colorScheme.primary
                        val remainingColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                        androidx.compose.foundation.Canvas(
                            modifier = Modifier.weight(1f).height(42.dp)
                                .pointerInput(peaks, durationMs) {
                                    detectTapGestures { offset ->
                                        if (durationMs > 0L && size.width > 0)
                                            onSeek((offset.x / size.width).coerceIn(0f, 1f))
                                    }
                                }
                        ) {
                            val step = size.width / peaks.size
                            val center = size.height / 2f
                            peaks.forEachIndexed { index, raw ->
                                // Contrast boost is visual only; don't change saved PCM.
                                val level = kotlin.math.sqrt(raw.coerceIn(0f, 1f))
                                val barHeight = (size.height * (0.15f + 0.80f * level))
                                    .coerceIn(3.dp.toPx(), size.height * 0.95f)
                                val x = (index + 0.5f) * step
                                drawLine(
                                    color = if ((index + 0.5f) / peaks.size <= progress)
                                        playedColor else remainingColor,
                                    start = androidx.compose.ui.geometry.Offset(x, center - barHeight / 2f),
                                    end = androidx.compose.ui.geometry.Offset(x, center + barHeight / 2f),
                                    strokeWidth = (step * 0.62f).coerceIn(2.dp.toPx(), 5.dp.toPx()),
                                    cap = androidx.compose.ui.graphics.StrokeCap.Round,
                                )
                            }
                        }
                    } else {
                        if (peaks?.isEmpty() == true) {
                            Text("Loading waveform…",
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            Slider(value = progress, onValueChange = onSeek,
                                modifier = Modifier.weight(1f), enabled = durationMs > 0L)
                        }
                    }
                    IconButton(onClick = onStop) {
                        Icon(Icons.Filled.Stop, contentDescription = "Stop playback")
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        formatDuration(positionMs),
                        style = MaterialTheme.typography.labelSmall,
                    )
                    Text(
                        formatDuration(durationMs.coerceAtLeast(positionMs)),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
            if (rec.silent) Text("Silent audio — check capture compatibility",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            if (rec.favorite) Text("★ Favorite", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary)
            if (rec.notes.isNotBlank()) Text(rec.notes, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun RecordingDetailsDialog(
    rec: Recording, playing: Boolean, active: Boolean, speed: Float, positionMs: Long, playbackDurationMs: Long,
    onSeek: (Long) -> Unit, onStop: () -> Unit, onDismiss: () -> Unit,
    onSave: (String, Boolean, String?, String?, String?, String?, String?, String?) -> Unit,
    onPlay: () -> Unit, onSpeed: () -> Unit,
    onBookmark: () -> Unit, onShareAudio: () -> Unit, onExportDetails: () -> Unit,
) {
    var notes by remember(rec.file.absolutePath) { mutableStateOf(rec.notes) }
    var favorite by remember(rec.file.absolutePath) { mutableStateOf(rec.favorite) }
    var contactName by remember(rec.file.absolutePath) { mutableStateOf(rec.contactName.orEmpty()) }
    var phoneNumber by remember(rec.file.absolutePath) { mutableStateOf(rec.phoneNumber.orEmpty()) }
    var countryCode by remember(rec.file.absolutePath) { mutableStateOf(rec.countryCode.orEmpty()) }
    var simLabel by remember(rec.file.absolutePath) { mutableStateOf(rec.simLabel.orEmpty()) }
    var carrier by remember(rec.file.absolutePath) { mutableStateOf(rec.carrier.orEmpty()) }
    var callFlowDirection by remember(rec.file.absolutePath) {
        mutableStateOf(RecordingListLabels.flowDirection(
            rec.direction, rec.callFlowDirection).name)
    }
    var editing by remember(rec.file.absolutePath) { mutableStateOf(false) }
    var moreOpen by remember(rec.file.absolutePath) { mutableStateOf(false) }
    var measuredDurationMs by remember(rec.file.absolutePath) { mutableStateOf(0L) }
    val context = LocalContext.current
    val callApp = rememberCallAppName(rec.sourcePackage)
    val number = rec.phoneNumbers.singleOrNull() ?: rec.phoneNumber?.takeIf { it.isNotBlank() }
        ?: rec.peer?.takeIf { com.vrec.app.calls.CallMetadataResolver.directNumber(it) != null }
    val totalDurationMs = when {
        active && playbackDurationMs > 0L -> playbackDurationMs
        rec.durationMs > 0L -> rec.durationMs
        else -> measuredDurationMs
    }
    val resolvedFlow = RecordingListLabels.flowDirection(rec.direction, rec.callFlowDirection)
    val callType = when {
        RecordingListLabels.sourceKind(rec.direction, rec.sourcePackage, rec.callType) ==
            RecordingListLabels.SourceKind.APP -> "VoIP call"
        resolvedFlow == CallDirection.INCOMING -> "Incoming call"
        resolvedFlow == CallDirection.OUTGOING -> "Outgoing call"
        else -> null
    }

    // Older recordings may have no duration sidecar. Read the media duration
    // off the UI thread; never infer it from size or a timestamp.
    LaunchedEffect(rec.file.absolutePath, rec.modifiedAt, rec.durationMs) {
        measuredDurationMs = 0L
        if (rec.durationMs <= 0L) measuredDurationMs = withContext(Dispatchers.IO) {
            runCatching {
                val metadata = MediaMetadataRetriever()
                try {
                    metadata.setDataSource(rec.file.absolutePath)
                    metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull()?.takeIf { it > 0L } ?: 0L
                } finally {
                    metadata.release()
                }
            }.getOrDefault(0L)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(RecordingListLabels.contact(
                    rec.latestCallName ?: rec.contactName, null, rec.peer, rec.phoneNumber, rec.file.name,
                    direction = resolvedFlow,
                    source = when {
                        rec.sourcePackage != null -> callApp
                        rec.direction == CallDirection.VOIP -> "VoIP"
                        rec.direction == CallDirection.INCOMING ||
                            rec.direction == CallDirection.OUTGOING -> "SIM"
                        else -> null
                    },
                    mediaType = rec.callMediaType,
                ), style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(callType ?: "Recording details", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Slider(
                        value = if (totalDurationMs > 0L)
                            (positionMs.toFloat() / totalDurationMs).coerceIn(0f, 1f)
                            else 0f,
                        onValueChange = { onSeek((it * totalDurationMs).toLong()) },
                        enabled = active && totalDurationMs > 0L,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(if (totalDurationMs > 0L) formatDuration(positionMs) else "-",
                            style = MaterialTheme.typography.labelMedium)
                        Text(if (totalDurationMs > 0L) formatDuration(totalDurationMs) else "-",
                            style = MaterialTheme.typography.labelMedium)
                    }
                    // Six aligned icons; overflow holds secondary actions on small phones.
                    Row(
                        Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RecordingDetailAction(
                            if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            if (playing) "Pause" else "Play", onClick = onPlay,
                            modifier = Modifier.weight(1f))
                        RecordingDetailAction(Icons.Filled.Stop, "Stop", onClick = onStop,
                            enabled = active, modifier = Modifier.weight(1f))
                        RecordingDetailAction(Icons.Filled.Speed, "${speed}x", onClick = onSpeed,
                            modifier = Modifier.weight(1f))
                        RecordingDetailAction(Icons.Filled.BookmarkAdd, "Mark", onClick = onBookmark,
                            enabled = active && totalDurationMs > 0L, modifier = Modifier.weight(1f))
                        RecordingDetailAction(Icons.Filled.Share, "Share", onClick = onShareAudio,
                            modifier = Modifier.weight(1f))
                        Box(Modifier.weight(1f)) {
                            RecordingDetailAction(Icons.Filled.MoreVert, "More",
                                onClick = { moreOpen = true }, modifier = Modifier.fillMaxWidth())
                            DropdownMenu(expanded = moreOpen, onDismissRequest = { moreOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text(if (editing) "Cancel editing" else "Edit details") },
                                    leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                                    onClick = { moreOpen = false; editing = !editing },
                                )
                                DropdownMenuItem(
                                    text = { Text("Export details") },
                                    leadingIcon = { Icon(Icons.Filled.Info, contentDescription = null) },
                                    onClick = { moreOpen = false; onExportDetails() },
                                )
                                if (number != null) {
                                    DropdownMenuItem(
                                        text = { Text("Call back") },
                                        leadingIcon = { Icon(Icons.Filled.Call, contentDescription = null) },
                                        onClick = {
                                            moreOpen = false
                                            runCatching {
                                                context.startActivity(Intent(Intent.ACTION_DIAL).apply {
                                                    data = android.net.Uri.parse("tel:" + android.net.Uri.encode(number))
                                                })
                                            }.onFailure {
                                                Toast.makeText(context, "Unable to open phone dialer", Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Copy number") },
                                        leadingIcon = { Icon(Icons.Filled.ContentCopy, contentDescription = null) },
                                        onClick = {
                                            moreOpen = false
                                            val clipboard = context.getSystemService(
                                                android.content.Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            clipboard.setPrimaryClip(ClipData.newPlainText("Phone number", number))
                                            Toast.makeText(context, "Number copied", Toast.LENGTH_SHORT).show()
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Column(Modifier.fillMaxWidth().weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                RecordingDetailSection("Call details") {
                    DetailLine("Call type", callType)
                    if (rec.direction == CallDirection.VOIP ||
                        rec.callType.equals("VOIP", ignoreCase = true)) {
                        DetailLine("Call medium", when (rec.callMediaType) {
                            "VIDEO" -> "Video call (audio recording)"
                            "VOICE" -> "Voice call"
                            else -> "Unknown"
                        })
                    }
                    DetailLine("Direction", RecordingListLabels.direction(
                        rec.direction, rec.callFlowDirection).takeIf {
                            it == "Incoming" || it == "Outgoing"
                        })
                    DetailLine("Call name (latest)", rec.latestCallName)
                    if (rec.callNameHistory.size > 1) {
                        DetailLine("Call name changes", rec.callNameHistory.joinToString("\n→ "))
                    }
                    if (rec.phoneNumbers.size > 1) {
                        DetailLine("Phone numbers", rec.phoneNumbers.joinToString("\n"))
                    } else DetailLine("Phone number", number)
                    DetailLine("Contact", rec.contactName)
                    DetailLine("Country", rec.countryCode)
                    DetailLine("SIM", rec.simLabel)
                    DetailLine("SIM slot", rec.simSlot?.let { "SIM $it" })
                    DetailLine("Carrier", rec.carrier)
                    DetailLine("Call app", callApp)
                }
                RecordingDetailSection("Timing") {
                    DetailLine("Recorded", rec.startedAt.takeIf { it > 0 }?.let { dateFmt.format(Date(it)) })
                    DetailLine("Recording length", totalDurationMs.takeIf { it > 0 }?.let(::formatDuration))
                    DetailLine("Call connected¹", rec.callConnectedAt?.let { dateFmt.format(Date(it)) })
                    DetailLine("Call ended¹", rec.callEndedAt?.let { dateFmt.format(Date(it)) })
                    DetailLine("Call length¹",
                        if (rec.callConnectedAt != null && rec.callEndedAt != null &&
                            rec.callEndedAt >= rec.callConnectedAt)
                            formatDuration(rec.callEndedAt - rec.callConnectedAt) else null)
                }
                RecordingDetailSection("Audio & file") {
                    DetailLine("Recording type", rec.recordingType?.name)
                    DetailLine("Source", rec.sourceLabel)
                    DetailLine("Capture diagnostics", rec.audioHealth)
                    if (rec.audioHealthWarning) {
                        Text(
                            "Audio warning: one or both channels were quiet, or clipping was detected. " +
                                "Channel activity does not prove both participants were recorded.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else if (rec.audioHealth != null) {
                        Text(
                            "PCM diagnostics describe sound levels only; verify both voices by listening.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    DetailLine("Filename", rec.file.name)
                    DetailLine("Size", rec.sizeBytes.takeIf { it > 0 }?.let(::formatSize))
                    DetailLine("Audio", when {
                        !rec.metadataAvailable -> null
                        rec.silent -> "No sound detected"
                        else -> "Not flagged silent"
                    })
                    DetailLine("Bookmarks", rec.bookmarksMs.takeIf { it.isNotEmpty() }
                        ?.joinToString { formatDuration(it) })
                    if (rec.notes.isNotBlank() && !editing) DetailLine("Notes", rec.notes)
                }
                if (rec.callConnectedAt != null || rec.callEndedAt != null) {
                    Text("¹ Call times are estimates from Android events, not audio duration.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (!rec.metadataAvailable) {
                    Text("Legacy recording: details not saved originally are shown as '-'.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (editing) {
                    RecordingDetailSection("Edit details") {
                        if (rec.direction == CallDirection.VOIP ||
                            rec.direction == CallDirection.INCOMING ||
                            rec.direction == CallDirection.OUTGOING ||
                            rec.callType.equals("VOIP", ignoreCase = true)) {
                            Text("Call direction", style = MaterialTheme.typography.labelMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf("UNKNOWN" to "Unknown", "INCOMING" to "Incoming",
                                    "OUTGOING" to "Outgoing").forEach { (value, label) ->
                                    FilterChip(selected = callFlowDirection == value,
                                        onClick = { callFlowDirection = value },
                                        label = { Text(label) })
                                }
                            }
                            Text("Correct the direction only if you know it. Otherwise keep Unknown.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        OutlinedTextField(value = contactName, onValueChange = { contactName = it },
                            label = { Text("Contact name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = phoneNumber, onValueChange = { phoneNumber = it },
                            label = { Text("Phone number") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = countryCode, onValueChange = { countryCode = it },
                            label = { Text("Country / calling code") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = simLabel, onValueChange = { simLabel = it },
                            label = { Text("SIM label") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = carrier, onValueChange = { carrier = it },
                            label = { Text("Carrier") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = notes, onValueChange = { notes = it.take(2000) },
                            label = { Text("Notes") }, modifier = Modifier.fillMaxWidth(),
                            minLines = 2, maxLines = 5)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.Checkbox(checked = favorite,
                                onCheckedChange = { favorite = it })
                            Text("Favorite")
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text("Close") }
                if (editing) Button(onClick = {
                    onSave(notes, favorite, contactName, phoneNumber, countryCode, simLabel,
                        carrier, callFlowDirection)
                }) { Text("Save changes") }
            }
        }
    }
}

@Composable
private fun RecordingDetailAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(1.dp)) {
        IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(42.dp)) {
            Icon(icon, contentDescription = label, modifier = Modifier.size(23.dp))
        }
        Text(label, maxLines = 1, style = MaterialTheme.typography.labelSmall,
            color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
            textAlign = TextAlign.Center)
    }
}

@Composable
private fun RecordingDetailSection(
    title: String,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
private fun DetailLine(label: String, value: String?) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top) {
        Text(label, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.43f))
        Text(value?.trim()?.takeUnless {
            it.isBlank() || it.equals("unknown", true) ||
                it.equals("unavailable", true) || it.equals("null", true)
        } ?: "-", style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(0.57f))
    }
}

@Composable
private fun rememberCallAppName(packageName: String?): String? {
    val app = LocalContext.current.applicationContext
    val name by produceState<String?>(null, packageName, app) {
        value = null
        if (packageName != null) value = withContext(Dispatchers.IO) {
            resolveCallAppName(app, packageName)
        }
    }
    return name
}

private fun resolveCallAppName(context: Context, packageName: String?): String? {
    val pkg = packageName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return runCatching {
        val info = context.packageManager.getApplicationInfo(pkg, 0)
        context.packageManager.getApplicationLabel(info).toString()
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: when (pkg) {
        "com.whatsapp" -> "WhatsApp"
        "com.whatsapp.w4b" -> "WhatsApp Business"
        "org.telegram.messenger" -> "Telegram"
        "org.thoughtcrime.securesms" -> "Signal"
        "com.facebook.orca" -> "Messenger"
        "com.viber.voip" -> "Viber"
        "com.skype.raider" -> "Skype"
        "com.google.android.apps.tachyon" -> "Google Meet"
        else -> pkg
    }
}

private val dateFmt = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
private fun directionLabel(d: CallDirection): String = when (d) {
    CallDirection.INCOMING -> "Incoming call"
    CallDirection.OUTGOING -> "Outgoing call"
    CallDirection.VOIP -> "VoIP call"
    CallDirection.UNKNOWN -> "Call direction unknown"
}
private fun filterLabel(f: RecordingFilter) = when (f) {
    RecordingFilter.ALL -> "All recordings"; RecordingFilter.INCOMING -> "Incoming"; RecordingFilter.OUTGOING -> "Outgoing"
    RecordingFilter.VOIP -> "VoIP"; RecordingFilter.FAVORITES -> "Favorites"; RecordingFilter.SILENT -> "Silent"
}
private fun sortLabel(s: RecordingSort) = when (s) {
    RecordingSort.NEWEST -> "Newest first"; RecordingSort.OLDEST -> "Oldest first"; RecordingSort.LONGEST -> "Longest first"
    RecordingSort.LARGEST -> "Largest first"; RecordingSort.NAME -> "Caller name"
}
private fun formatDuration(ms: Long): String {
    val totalSec = ms.coerceAtLeast(0) / 1000
    return "%d:%02d".format(totalSec / 60, totalSec % 60)
}
private fun formatSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return "%.1f KB".format(Locale.ROOT, kb)
    val mb = kb / 1024.0
    if (mb < 1024) return "%.1f MB".format(Locale.ROOT, mb)
    return "%.2f GB".format(Locale.ROOT, mb / 1024.0)
}
