package com.vrec.app.recording

/** Look only at recordings from the explicit test window; never guess between calls. */
internal object GuidedTestCallPolicy {
    const val WINDOW_MS = 5 * 60_000L

    data class Candidate(val path: String, val startedAt: Long, val savedCellularCapture: Boolean)

    sealed interface Match {
        data object None : Match
        data object Ambiguous : Match
        data class One(val path: String) : Match
    }

    enum class Audio { SILENT_FLAG, NOT_CONFIRMED, WARNING, DECODED }

    fun audioStatus(silent: Boolean, hasSamples: Boolean, warning: Boolean): Audio = when {
        silent -> Audio.SILENT_FLAG
        !hasSamples -> Audio.NOT_CONFIRMED
        warning -> Audio.WARNING
        else -> Audio.DECODED
    }

    fun withinWindow(startedAt: Long, now: Long): Boolean =
        startedAt > 0L && now >= startedAt && now - startedAt <= WINDOW_MS

    fun match(startedAt: Long, now: Long, candidates: Iterable<Candidate>): Match {
        if (startedAt <= 0L || now < startedAt) return Match.None
        val windowEnd = startedAt + WINDOW_MS.coerceAtMost(Long.MAX_VALUE - startedAt)
        val matches = candidates.asSequence()
            .filter { it.savedCellularCapture && it.startedAt in startedAt..minOf(now, windowEnd) }
            .map { it.path }.distinct().take(2).toList()
        return when (matches.size) {
            0 -> Match.None
            1 -> Match.One(matches.single())
            else -> Match.Ambiguous
        }
    }
}
