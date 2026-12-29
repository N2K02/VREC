package com.vrec.app.transcript

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A recording as 16 kHz sound. */
internal interface CallSound {
    fun durationMs(): Long

    /**
     * Reads from [fromMs] to the end. [use] gets the time of the first sample of the whole reading
     * and one chunk of 16 kHz audio, and returns false to stop. True when the end was reached.
     */
    fun read(fromMs: Long, use: (firstMs: Long, samples: FloatArray) -> Boolean): Boolean
}

/** Decodes a saved recording piece by piece into what the speech model listens to. */
internal class RecordingAudio(private val file: File) : CallSound {
    override fun durationMs(): Long = open().let { (extractor, format) ->
        try { if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) / 1000 else 0L }
        finally { extractor.release() }
    }

    private fun open(): Pair<MediaExtractor, MediaFormat> {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            for (track in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(track)
                if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    extractor.selectTrack(track)
                    return extractor to format
                }
            }
            throw IOException("No audio in this recording")
        } catch (error: Exception) {
            extractor.release()
            throw error
        }
    }

    override fun read(fromMs: Long, use: (firstMs: Long, samples: FloatArray) -> Boolean): Boolean {
        val (extractor, format) = open()
        var codec: MediaCodec? = null
        try {
            if (fromMs > 0L) extractor.seekTo(fromMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()
            val info = MediaCodec.BufferInfo()
            var resampler: SpeechSamples? = null
            var pcm = decoder.outputFormat
            var firstMs = -1L
            var inputDone = false
            var idle = 0
            while (true) {
                if (!inputDone) {
                    val index = decoder.dequeueInputBuffer(5_000L)
                    if (index >= 0) {
                        val size = extractor.readSampleData(decoder.getInputBuffer(index)!!, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(index, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(index, 0, size, extractor.sampleTime.coerceAtLeast(0L), 0)
                            extractor.advance()
                        }
                    }
                }
                val index = decoder.dequeueOutputBuffer(info, 5_000L)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    pcm = decoder.outputFormat
                    resampler = null
                } else if (index >= 0) {
                    idle = 0
                    var goOn = true
                    if (info.size > 0) {
                        val rate = pcm.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        val channels = pcm.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        val convert = resampler ?: SpeechSamples(rate, channels).also { resampler = it }
                        if (firstMs < 0L) firstMs = info.presentationTimeUs / 1000
                        val samples = convert.add(floats(decoder.getOutputBuffer(index)!!, info, pcm))
                        if (samples.isNotEmpty()) goOn = use(firstMs, samples)
                    }
                    decoder.releaseOutputBuffer(index, false)
                    if (!goOn) return false
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
                } else if (++idle > 2_000) throw IOException("The recording could not be decoded")
            }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
    }

    private fun floats(buffer: ByteBuffer, info: MediaCodec.BufferInfo, format: MediaFormat): FloatArray {
        val data = buffer.duplicate().apply { position(info.offset); limit(info.offset + info.size) }.slice().order(ByteOrder.nativeOrder())
        val encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) format.getInteger(MediaFormat.KEY_PCM_ENCODING)
            else AudioFormat.ENCODING_PCM_16BIT
        if (encoding == AudioFormat.ENCODING_PCM_FLOAT) return data.asFloatBuffer().let { f -> FloatArray(f.remaining()).also(f::get) }
        val shorts = data.asShortBuffer()
        return FloatArray(shorts.remaining()) { shorts.get(it) / 32768f }
    }
}
