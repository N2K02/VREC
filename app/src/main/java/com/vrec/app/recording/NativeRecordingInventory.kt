package com.vrec.app.recording

import com.vrec.app.Log
import java.util.concurrent.atomic.AtomicBoolean

/** Bounded primitive-only metadata batch. No file, identity, name or audio reaches JNI. */
internal object NativeRecordingInventory {
    const val MAX_ROWS = 16_384
    private val available by lazy {
        try { System.loadLibrary("vrec_ogg_integrity"); true }
        catch (_: LinkageError) { false }
        catch (_: SecurityException) { false }
    }
    private val summaryReported = AtomicBoolean(false)
    private val retentionReported = AtomicBoolean(false)
    private external fun summarizeNative(keys: LongArray, output: LongArray): Int
    private external fun retentionNative(keys: LongArray, days: Int, now: Long, output: IntArray): Int

    fun summarize(recordings: List<Recording>): RecordingLibraryStats? {
        val size = recordings.size
        if (size !in 1..MAX_ROWS || !available) return null
        val keys = LongArray(size * 2)
        recordings.forEachIndexed { i, row ->
            keys[i * 2] = row.durationMs
            keys[i * 2 + 1] = row.sizeBytes
        }
        val result = LongArray(3)
        val count = try { summarizeNative(keys, result) }
        catch (_: LinkageError) { return null }
        catch (_: SecurityException) { return null }
        if (count != 3 || result[0] < 0 || result[1] < 0 || result[2] !in 0L..1L) return null
        if (summaryReported.compareAndSet(false, true))
            runCatching { Log.i("Recording inventory summary: Rust") }
        return RecordingLibraryStats(size, result[0], result[1], result[2] == 1L)
    }

    /** These row indices are only an optimization. Managed retention policy and
     * the synchronized fresh file/metadata verification remain mandatory. */
    fun retentionCandidates(recordings: List<Recording>, days: Int, now: Long): IntArray? {
        val size = recordings.size
        if (size !in 1..MAX_ROWS || days !in setOf(30, 90, 180, 365) || !available) return null
        val keys = LongArray(size * 2)
        recordings.forEachIndexed { i, row ->
            keys[i * 2] = row.startedAt
            keys[i * 2 + 1] = if (row.favorite) 1L else 0L
        }
        val output = IntArray(size)
        val count = try { retentionNative(keys, days, now, output) }
        catch (_: LinkageError) { return null }
        catch (_: SecurityException) { return null }
        if (count !in 0..size) return null
        var previous = -1
        for (i in 0 until count) {
            val id = output[i]
            if (id !in 0 until size || id <= previous) return null
            previous = id
        }
        if (retentionReported.compareAndSet(false, true))
            runCatching { Log.i("Recording retention candidates: Rust") }
        return output.copyOf(count)
    }
}
