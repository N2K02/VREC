package com.vrec.app.transcript

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Turns decoded audio into what the speech model listens to: one channel at 16 kHz. Works on a
 * stream of chunks, so an hour-long call never has to fit in memory.
 */
internal class SpeechSamples(private val inputRate: Int, private val channels: Int,
    private val preferNative: Boolean = true) {
    init { require(inputRate > 0 && channels > 0) }

    private val step = inputRate.toDouble() / RATE
    /** Mono samples not used up yet, and the input position of the first of them. */
    private var held = FloatArray(0)
    private var heldStart = 0L
    private var nextOutput = 0L
    private val nativeTail = FloatArray(NativePcmProcessing.MAX_HELD)
    private val nativeState = LongArray(3)

    /** MediaCodec's borrowed direct buffer is consumed synchronously, then
     * released by its owner. Retain exactly the existing managed fallback
     * whenever native is absent, malformed, oversized or unsupported. */
    fun addPcm(buffer: ByteBuffer, offset: Int, size: Int, floatPcm: Boolean): FloatArray {
        if (preferNative) {
            NativePcmProcessing.convert(buffer, offset, size, floatPcm, inputRate, channels,
                held, heldStart, nextOutput, nativeTail, nativeState)?.let { batch ->
                // Commit only after a complete valid output. A rejected JNI batch
                // does not advance time or consume samples from the fallback.
                held = batch.held
                heldStart = batch.heldStart
                nextOutput = batch.next
                return batch.output
            }
        }
        val data = buffer.duplicate().apply { position(offset); limit(offset + size) }
            .slice().order(ByteOrder.nativeOrder())
        val samples = if (floatPcm) data.asFloatBuffer().let { f ->
            FloatArray(f.remaining()).also(f::get)
        } else data.asShortBuffer().let { shorts ->
            FloatArray(shorts.remaining()) { shorts.get(it) / 32768f }
        }
        return add(samples)
    }

    /** [samples] are interleaved, -1..1. */
    fun add(samples: FloatArray, count: Int = samples.size): FloatArray {
        val frames = count / channels
        val mono = FloatArray(held.size + frames)
        held.copyInto(mono)
        for (frame in 0 until frames) {
            var sum = 0f
            for (channel in 0 until channels) sum += samples[frame * channels + channel]
            mono[held.size + frame] = sum / channels
        }
        if (inputRate == RATE) {
            held = FloatArray(0)
            return mono
        }
        val available = heldStart + mono.size
        val out = FloatArray(((available / step) - nextOutput).toInt().coerceAtLeast(0) + 1)
        var written = 0
        while (true) {
            val from = nextOutput * step
            val to = from + maxOf(step, 1.0)
            if (to + 1 > available || written == out.size) break
            out[written++] = if (step > 1.0) average(mono, from, to) else between(mono, from)
            nextOutput++
        }
        val keepFrom = (nextOutput * step).toLong().coerceIn(heldStart, available)
        held = mono.copyOfRange((keepFrom - heldStart).toInt(), mono.size)
        heldStart = keepFrom
        return out.copyOf(written)
    }

    /** Averaging over the whole step keeps high sounds from folding back as noise. */
    private fun average(mono: FloatArray, from: Double, to: Double): Float {
        var sum = 0.0
        var position = from
        while (position < to) {
            val index = position.toLong()
            val end = minOf(to, index + 1.0)
            sum += mono[(index - heldStart).toInt()] * (end - position)
            position = end
        }
        return (sum / (to - from)).toFloat()
    }

    private fun between(mono: FloatArray, position: Double): Float {
        val index = (position.toLong() - heldStart).toInt()
        val part = (position - position.toLong()).toFloat()
        return mono[index] * (1 - part) + mono[index + 1] * part
    }

    companion object { const val RATE = 16_000 }
}
