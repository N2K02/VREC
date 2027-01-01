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
        fun from(recordings: List<Recording>, preferNative: Boolean = true): RecordingLibraryStats {
            if (preferNative) NativeRecordingInventory.summarize(recordings)?.let { return it }
            // Fallback is also one bounded-memory pass; bad/huge metadata must
            // never turn a displayed duration or byte total negative.
            var duration = 0L
            var bytes = 0L
            var unknown = false
            recordings.forEach { recording ->
                duration = addNonnegativeSaturated(duration, recording.durationMs)
                bytes = addNonnegativeSaturated(bytes, recording.sizeBytes)
                unknown = unknown || recording.durationMs <= 0L
            }
            return RecordingLibraryStats(recordings.size, duration, bytes, unknown)
        }

        private fun addNonnegativeSaturated(total: Long, raw: Long): Long {
            val value = raw.coerceAtLeast(0L)
            return if (value > Long.MAX_VALUE - total) Long.MAX_VALUE else total + value
        }
    }
}
