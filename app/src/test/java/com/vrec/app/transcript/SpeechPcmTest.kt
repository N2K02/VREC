package com.vrec.app.transcript

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random

class SpeechPcmTest {
    private fun pcm(values: FloatArray, floatPcm: Boolean, direct: Boolean, offset: Int, odd: Boolean): ByteBuffer {
        val width = if (floatPcm) 4 else 2
        val size = values.size * width + if (odd) 1 else 0
        val buffer = (if (direct) ByteBuffer.allocateDirect(offset + size + 3)
            else ByteBuffer.allocate(offset + size + 3)).order(ByteOrder.nativeOrder())
        buffer.position(offset)
        values.forEach { if (floatPcm) buffer.putFloat(it) else buffer.putShort((it * 32768f).toInt().toShort()) }
        if (odd) buffer.put(7)
        buffer.position(0)
        buffer.limit(offset + size)
        return buffer
    }

    private fun legacy(buffer: ByteBuffer, offset: Int, size: Int, floatPcm: Boolean): FloatArray {
        val data = buffer.duplicate().apply { position(offset); limit(offset + size) }
            .slice().order(ByteOrder.nativeOrder())
        return if (floatPcm) data.asFloatBuffer().let { f -> FloatArray(f.remaining()).also(f::get) }
        else data.asShortBuffer().let { s -> FloatArray(s.remaining()) { s.get(it) / 32768f } }
    }

    @Test fun decodedBlocksMatchOriginalAcrossRatesChannelsAndFallbackTransitions() {
        val random = Random(123)
        for (rate in listOf(8000, 11025, 16000, 22050, 44100, 48000, 192000))
            for (channels in listOf(1, 2, 3, 8))
                for (floatPcm in listOf(false, true)) {
                    val reference = SpeechSamples(rate, channels, preferNative = false)
                    val target = SpeechSamples(rate, channels)
                    repeat(20) { chunk ->
                        // Deliberately vary chunk size, unaligned offsets,
                        // incomplete frames and direct/managed buffer transitions.
                        val values = FloatArray((1 + random.nextInt(105)) * channels + chunk % channels) {
                            (random.nextInt(65536) - 32768) / 32768f
                        }
                        val offset = chunk % 5
                        val buffer = pcm(values, floatPcm, chunk % 3 != 1, offset, chunk % 2 == 0)
                        val size = buffer.limit() - offset
                        val before = buffer.position()
                        val expected = reference.add(legacy(buffer, offset, size, floatPcm))
                        val actual = target.addPcm(buffer, offset, size, floatPcm)
                        assertArrayEquals("rate=$rate channels=$channels chunk=$chunk", expected, actual, 0.000001f)
                        assertEquals("borrowed codec buffer position unchanged", before, buffer.position())
                        assertEquals(offset + size, buffer.limit())
                    }
                }
    }

    @Test fun invalidSliceDoesNotAdvanceFallbackAndNonfiniteInputIsHandledByLegacy() {
        val reference = SpeechSamples(48000, 1, preferNative = false)
        val target = SpeechSamples(48000, 1)
        val buffer = pcm(FloatArray(100) { it / 100f }, true, true, 3, false)
        assertThrows(IllegalArgumentException::class.java) { target.addPcm(buffer, 3, buffer.capacity(), true) }
        val size = buffer.limit() - 3
        assertArrayEquals(reference.add(legacy(buffer, 3, size, true)),
            target.addPcm(buffer, 3, size, true), 0f)
        val strange = pcm(floatArrayOf(Float.NaN, 0.1f, -0.2f, Float.POSITIVE_INFINITY, 0f, 0f, 0f), true, true, 0, false)
        assertArrayEquals(reference.add(legacy(strange, 0, strange.limit(), true)),
            target.addPcm(strange, 0, strange.limit(), true), 0.000001f)
        assertNull(NativePcmProcessing.peak(ByteBuffer.allocate(8), 0, 8, false))
    }
}
