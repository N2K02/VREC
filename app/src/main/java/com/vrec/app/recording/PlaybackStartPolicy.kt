package com.vrec.app.recording

/** Main-thread playback intent. Focus gain or a route reconnect never creates an intent. */
internal class PlaybackStartPolicy {
    private var ready = false
    var wantsPlayback = false
        private set
    var playing = false
        private set

    val canStart get() = ready && wantsPlayback && !playing

    fun load() {
        stop()
        requestPlayback()
    }

    fun prepared() { ready = true }
    fun requestPlayback() { wantsPlayback = true }

    fun focusResult(granted: Boolean): Boolean {
        if (!canStart) return false
        if (granted) playing = true else pause()
        return granted
    }

    fun pause() {
        wantsPlayback = false
        playing = false
    }

    fun stop() {
        pause()
        ready = false
    }
}
