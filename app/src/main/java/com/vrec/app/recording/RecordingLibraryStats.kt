package com.vrec.app.recording

/** Summary of the same saved audio entries shown by the recording library.
 * The caller reads the library on an IO dispatcher; no extra file reads here.
 */
internal data class RecordingLibraryStats(
    val count: Int,
    val durationMs: Long,
    val audioBytes: Long,
    val hasUnknownDuration: Boolean,
) {
    fun durationLabel(): String {
        val seconds = durationMs / 1000
        val hours = seconds / 3600
        val minutes = (seconds % 3600) / 60
        val remainder = seconds % 60
        return when {
            hours > 0 -> "${hours}h ${minutes}m ${remainder}s"
            minutes > 0 -> "${minutes}m ${remainder}s"
            else -> "${remainder}s"
        }
    }

    companion object {
        fun from(recordings: List<Recording>): RecordingLibraryStats = RecordingLibraryStats(
            count = recordings.size,
            durationMs = recordings.sumOf { it.durationMs.coerceAtLeast(0L) },
            audioBytes = recordings.sumOf { it.sizeBytes.coerceAtLeast(0L) },
            hasUnknownDuration = recordings.any { it.durationMs <= 0L },
        )
    }
}
