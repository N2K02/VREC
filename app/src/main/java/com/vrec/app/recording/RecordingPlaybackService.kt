package com.vrec.app.recording

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.vrec.app.MainActivity
import com.vrec.app.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Playback belongs to a media foreground service, not to a Compose screen. */
class RecordingPlaybackService : Service() {
    companion object {
        const val CHANNEL = "vrec_playback"
        const val ACTION_PLAY = "com.vrec.app.playback.PLAY"
        const val ACTION_PAUSE = "com.vrec.app.playback.PAUSE"
        const val ACTION_STOP = "com.vrec.app.playback.STOP"
        private const val ACTION_TOGGLE = "com.vrec.app.playback.TOGGLE"
        private const val ACTION_SEEK = "com.vrec.app.playback.SEEK"
        private const val ACTION_SPEED = "com.vrec.app.playback.SPEED"
        private const val ID = 876
        private val state = MutableStateFlow(PlaybackSnapshot())
        internal val snapshot = state.asStateFlow()
        private var owner: RecordingPlaybackService? = null

        internal fun toggle(context: Context, rec: Recording, speed: Float): Boolean =
            request(context, ACTION_TOGGLE) {
                putExtra("path", rec.file.absolutePath)
                putExtra("title", rec.displayName.take(90).ifBlank { "Saved recording" })
                putExtra("details", RecordingPlaybackLabels.details(
                    sourcePackage = rec.sourcePackage,
                    direction = rec.callFlowDirection ?: rec.direction.name,
                    startedAt = rec.startedAt,
                ))
                putExtra("duration", rec.durationMs.coerceAtLeast(0L))
                putExtra("speed", speed)
            }

        internal fun seek(context: Context, path: String, positionMs: Long): Boolean =
            request(context, ACTION_SEEK) { putExtra("path", path); putExtra("position", positionMs) }

        internal fun speed(context: Context, path: String, speed: Float): Boolean =
            request(context, ACTION_SPEED) { putExtra("path", path); putExtra("speed", speed) }

        /** Called by the main-thread UI to read position without owning the player. */
        internal fun positionMs(path: String): Long =
            owner?.takeIf { it.currentPath == path }?.let { service ->
                runCatching { service.player?.currentPosition?.toLong() }.getOrNull()
            } ?: 0L

        fun send(context: Context, action: String): Boolean = request(context, action) {}

        private fun request(context: Context, action: String, extras: Intent.() -> Unit): Boolean {
            val intent = Intent(context, RecordingPlaybackService::class.java).setAction(action).apply(extras)
            return runCatching {
                if (action == ACTION_TOGGLE) context.startForegroundService(intent)
                else context.startService(intent)
            }.onFailure {
                com.vrec.app.Log.w("Unable to open playback controls", it)
            }.isSuccess
        }
    }

    internal data class PlaybackSnapshot(
        val path: String? = null,
        val paused: Boolean = false,
        val durationMs: Long = 0L,
        val speed: Float = 1f,
        val error: String? = null,
    )

    private var session: MediaSession? = null
    private var player: MediaPlayer? = null
    private var currentPath: String? = null
    private var playbackTitle = "Saved recording"
    private var playbackDetails = "VRec"
    private var playbackDurationMs = 0L
    private var desiredSpeed = 1f
    private val playback = PlaybackStartPolicy()
    private var receiverRegistered = false
    private var focusHeld = false
    private val paused get() = !playback.playing
    private val audioManager by lazy { getSystemService(AudioManager::class.java) }
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focusRequest by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener { change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS,
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                        if (playback.playing) pause()
                    }
                }
            }
            .build()
    }
    private val routeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY &&
                currentPath != null && playback.wantsPlayback) pause()
        }
    }

    override fun onCreate() {
        super.onCreate()
        owner = this
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Recording playback", NotificationManager.IMPORTANCE_LOW)
        )
        session = MediaSession(this, "VRec playback").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { resume() }
                override fun onPause() { pause() }
                override fun onStop() { stopPlayback() }
                override fun onSeekTo(pos: Long) { seekTo(pos) }
            })
            isActive = true
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopPlayback()
            ACTION_TOGGLE -> {
                val path = intent.getStringExtra("path")
                if (path.isNullOrBlank()) {
                    if (currentPath == null) stopPlayback()
                    return START_NOT_STICKY
                }
                if (path == currentPath) {
                    runCatching { promote() }
                        .onSuccess { if (playback.wantsPlayback) pause() else resume() }
                        .onFailure { stopPlayback("Playback notification could not be started.") }
                } else {
                    open(path, intent)
                }
            }
            ACTION_PAUSE -> if (currentPath != null) pause()
            ACTION_PLAY -> if (currentPath != null) resume()
            ACTION_SEEK -> if (currentPath != null && currentPath == intent.getStringExtra("path")) {
                seekTo(intent.getLongExtra("position", 0L))
            }
            ACTION_SPEED -> if (currentPath != null && currentPath == intent.getStringExtra("path")) {
                desiredSpeed = normalizeSpeed(intent.getFloatExtra("speed", 1f))
                // Updating PlaybackParams on a paused/prepared MediaPlayer can start it.
                if (playback.playing && !applySpeed()) {
                    stopPlayback("Could not change playback speed.")
                } else {
                    refresh()
                }
            }
        }
        if (currentPath == null) stopSelf(startId)
        return START_NOT_STICKY
    }

    private fun open(path: String, intent: Intent) {
        clearPlayer()
        playback.load()
        currentPath = path
        playbackTitle = intent.getStringExtra("title") ?: "Saved recording"
        playbackDetails = intent.getStringExtra("details") ?: "VRec"
        playbackDurationMs = intent.getLongExtra("duration", 0L)
        desiredSpeed = normalizeSpeed(intent.getFloatExtra("speed", 1f))
        runCatching {
            // On Android 15+, playback focus is denied to background apps without an active FGS.
            promote()
            if (!receiverRegistered) {
                ContextCompat.registerReceiver(this, routeReceiver,
                    IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
                receiverRegistered = true
            }
            refresh()
            val next = MediaPlayer()
            player = next
            next.setAudioAttributes(attributes)
            next.setOnPreparedListener {
                if (player === next) {
                    playbackDurationMs = next.duration.toLong().coerceAtLeast(0L)
                    playback.prepared()
                    startIfReady()
                }
            }
            next.setOnCompletionListener { if (player === next) stopPlayback() }
            next.setOnErrorListener { _, _, _ ->
                if (player === next) stopPlayback("Could not play this recording. The file may be unavailable or unsupported.")
                true
            }
            next.setDataSource(path)
            next.prepareAsync()
        }.onFailure {
            com.vrec.app.Log.w("Unable to prepare saved recording", it)
            stopPlayback("Could not play this recording. The file may be unavailable or unsupported.")
        }
    }

    private fun promote() {
        val notice = notification()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(ID, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else startForeground(ID, notice)
    }

    private fun pause() {
        val wasPlaying = playback.playing
        playback.pause()
        if (wasPlaying && runCatching { player?.pause() }.isFailure) {
            stopPlayback("Could not pause playback.")
            return
        }
        abandonFocus()
        refresh()
    }

    private fun resume() {
        if (currentPath == null || playback.playing) return
        playback.requestPlayback()
        startIfReady()
    }

    private fun startIfReady() {
        val readyPlayer = player
        if (readyPlayer != null && playback.canStart) {
            val granted = runCatching { audioManager.requestAudioFocus(focusRequest) }
                .getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (!playback.focusResult(granted)) {
                refresh("Could not get audio focus. Tap Play to retry.")
                return
            }
            focusHeld = true
            if (!runCatching { readyPlayer.start() }.isSuccess || !applySpeed()) {
                stopPlayback("Could not start playback.")
                return
            }
        }
        refresh()
    }

    private fun applySpeed(): Boolean = runCatching {
        player?.let { it.playbackParams = it.playbackParams.setSpeed(desiredSpeed) }
    }.isSuccess

    private fun normalizeSpeed(speed: Float): Float = speed.takeIf { it in 1f..2f } ?: 1f

    private fun seekTo(positionMs: Long) {
        runCatching { player?.seekTo(positionMs.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()) }
        refresh()
    }

    private fun abandonFocus() {
        if (!focusHeld) return
        focusHeld = false
        runCatching { audioManager.abandonAudioFocusRequest(focusRequest) }
    }

    private fun clearPlayer() {
        val previous = player
        player = null
        runCatching { previous?.release() }
        playback.stop()
        abandonFocus()
    }

    private fun stopPlayback(error: String? = null) {
        clearPlayer()
        currentPath = null
        state.value = PlaybackSnapshot(error = error)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun refresh(error: String? = null) {
        if (currentPath == null) return
        state.value = PlaybackSnapshot(currentPath, paused, playbackDurationMs, desiredSpeed, error)
        getSystemService(NotificationManager::class.java).notify(ID, notification())
    }

    private fun control(action: String, code: Int): PendingIntent =
        PendingIntent.getService(this, code,
            Intent(this, RecordingPlaybackService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun notification(): Notification {
        val state = if (paused) PlaybackState.STATE_PAUSED else PlaybackState.STATE_PLAYING
        session?.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, playbackTitle)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, playbackDetails)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, "VRec recordings")
            .putLong(MediaMetadata.METADATA_KEY_DURATION,
                playbackDurationMs.takeIf { it > 0L }
                    ?: runCatching { player?.duration?.toLong() }.getOrNull() ?: 0L)
            .build())
        session?.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_STOP or PlaybackState.ACTION_SEEK_TO)
            .setState(state, runCatching { player?.currentPosition?.toLong() }.getOrNull() ?: 0L,
                if (paused) 0f else desiredSpeed)
            .build())
        val home = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(com.vrec.app.R.drawable.ic_stat_app)
            .setContentTitle(playbackTitle)
            .setContentText(playbackDetails)
            .setSubText("VRec · Recording playback")
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(Notification.Builder(this, CHANNEL)
                .setSmallIcon(com.vrec.app.R.drawable.ic_stat_app)
                .setContentTitle("VRec playback")
                .setContentText("Recording playback")
                .build())
            .setContentIntent(home)
            .setOngoing(!paused)
            .setStyle(Notification.MediaStyle().setMediaSession(session?.sessionToken))
            .addAction(Notification.Action.Builder(
                R.drawable.ic_stop, if (paused) "Play" else "Pause",
                control(if (paused) ACTION_PLAY else ACTION_PAUSE, 1)).build())
            .addAction(Notification.Action.Builder(R.drawable.ic_stop, "Stop",
                control(ACTION_STOP, 2)).build())
            .build()
    }

    override fun onDestroy() {
        // Drop pending prepare callbacks and never leave speech running without controls.
        clearPlayer()
        if (receiverRegistered) unregisterReceiver(routeReceiver)
        session?.release()
        session = null
        if (owner === this) {
            owner = null
            val error = state.value.error
            state.value = PlaybackSnapshot(error = error)
        }
        super.onDestroy()
    }
}
