package com.vrec.app.transcript

import com.vrec.app.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

/** One synchronous direct PCM block, without copying audio into a JVM input
 * array first. State scratch belongs to the caller, never to a native pointer.
 * No strings, paths, recording identity, permissions or network cross JNI. */
internal object NativePcmProcessing {
    const val MAX_HELD = 32
    private const val MAX_BYTES = 1024 * 1024
    private const val MAX_OUTPUT = 1_048_576
    private const val MAX_POSITION = 281_474_976_710_656L
    private val available by lazy {
        try {
            System.loadLibrary("vrec_ogg_integrity")
            ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN
        } catch (_: LinkageError) { false }
        catch (_: SecurityException) { false }
    }
    private val speechLogged = AtomicBoolean(false)
    private val waveformLogged = AtomicBoolean(false)
    internal data class Batch(val output: FloatArray, val held: FloatArray, val heldStart: Long, val next: Long)

    private external fun resampleNative(buffer: ByteBuffer, offset: Int, size: Int, code: Int,
        rate: Int, channels: Int, held: FloatArray, heldStart: Long, next: Long,
        tail: FloatArray, state: LongArray): FloatArray?
    private external fun peakNative(buffer: ByteBuffer, offset: Int, size: Int, code: Int): Float

    private external fun quietPreviewNative(windows: Int, maximum: Float): Int

    fun reportPreview(windows: Int, maximum: Float) {
        if (!available) return
        try {
            if (quietPreviewNative(windows, maximum) == 1) {
                Log.i("Waveform preview: all sampled windows near silent")
            }
        } catch (_: LinkageError) { }
        catch (_: RuntimeException) { }
    }

    private fun valid(buffer: ByteBuffer, offset: Int, size: Int): Boolean =
        available && buffer.isDirect && offset >= 0 && size in 0..MAX_BYTES &&
            offset <= buffer.limit() && size <= buffer.limit() - offset

    fun convert(buffer: ByteBuffer, offset: Int, size: Int, floatPcm: Boolean, rate: Int, channels: Int,
        held: FloatArray, heldStart: Long, next: Long, tail: FloatArray, state: LongArray): Batch? {
        if (!valid(buffer, offset, size) || rate !in 8000..192000 || channels !in 1..8 ||
            held.size > MAX_HELD || heldStart !in 0..MAX_POSITION || next !in 0..MAX_POSITION ||
            tail.size != MAX_HELD || state.size != 3) return null
        val output = (try {
            resampleNative(buffer, offset, size, if (floatPcm) 1 else 0, rate, channels,
                held, heldStart, next, tail, state)
        } catch (_: LinkageError) { null }
        catch (_: SecurityException) { null }) ?: return null
        val count = state[2]
        if (output.size > MAX_OUTPUT || count !in 0..MAX_HELD.toLong() ||
            state[0] !in heldStart..MAX_POSITION || state[1] !in next..MAX_POSITION) return null
        if (speechLogged.compareAndSet(false, true)) {
            // Marker only: never sample data, names, lengths or identifiers.
            try { Log.i("Speech PCM conversion: Rust") } catch (_: RuntimeException) { }
        }
        return Batch(output, tail.copyOf(count.toInt()), state[0], state[1])
    }

    fun peak(buffer: ByteBuffer, offset: Int, size: Int, floatPcm: Boolean): Float? {
        if (!valid(buffer, offset, size)) return null
        val value = try { peakNative(buffer, offset, size, if (floatPcm) 1 else 0) }
        catch (_: LinkageError) { return null }
        catch (_: SecurityException) { return null }
        if (!value.isFinite() || value !in 0f..1f) return null
        if (waveformLogged.compareAndSet(false, true)) {
            try { Log.i("Waveform PCM peak: Rust") } catch (_: RuntimeException) { }
        }
        return value
    }
}
