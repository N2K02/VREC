package com.vrec.app.transcript

import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File
import kotlin.math.abs

/** Turns one stretch of speech into text. */
internal interface SpeechWriter : AutoCloseable { fun write(samples: FloatArray): String }

private class WhisperWriter(folder: File, model: TranscriptModel, language: String, threads: Int) : SpeechWriter {
    private val recognizer = OfflineRecognizer(config = OfflineRecognizerConfig(
        modelConfig = OfflineModelConfig(
            whisper = OfflineWhisperModelConfig(
                encoder = File(folder, model.encoder.name).path,
                decoder = File(folder, model.decoder.name).path,
                language = language, task = "transcribe", tailPaddings = 500,
            ),
            tokens = File(folder, model.tokens.name).path,
            modelType = "whisper", numThreads = threads, debug = false,
        ),
    ))

    override fun write(samples: FloatArray): String {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(SpeechEngine.louder(samples), SpeechSamples.RATE)
            recognizer.decode(stream)
            return recognizer.getResult(stream).text
        } finally {
            stream.release()
        }
    }

    override fun close() = recognizer.release()
}

/** Listens to 16 kHz audio and hands back what was said, stretch by stretch. Runs without internet. */
internal class SpeechEngine(folder: File, val model: TranscriptModel, val language: String, val threads: Int) : AutoCloseable {
    class Heard(val startSample: Long, val endSample: Long, val text: String)

    private val writer: SpeechWriter =
        if (model == TranscriptModel.KREOL) KreolWriter(folder, threads) else WhisperWriter(folder, model, language, threads)
    private val voice = Vad(config = VadModelConfig(
        sileroVadModelConfig = SileroVadModelConfig(
            model = File(folder, TranscriptModel.VOICE.name).path,
            threshold = 0.4f, minSilenceDuration = 0.5f, minSpeechDuration = 0.25f,
            // Whisper listens to at most 30 seconds at a time, and Kreol was trained on up to 20.
            windowSize = 512, maxSpeechDuration = 20f,
        ),
        sampleRate = SpeechSamples.RATE, numThreads = 1,
    ))

    val speaking: Boolean get() = voice.isSpeechDetected()
    val nothingWaiting: Boolean get() = voice.empty()

    /** A new recording. */
    fun reset() { voice.clear(); voice.reset() }

    fun listen(samples: FloatArray) = voice.acceptWaveform(samples)

    /** No more audio is coming. */
    fun finish() = voice.flush()

    /** The next finished stretch of speech, written down; null when there is none waiting. */
    fun next(): Heard? {
        if (voice.empty()) return null
        val segment = voice.front()
        voice.pop()
        val start = segment.start.toLong()
        return Heard(start, start + segment.samples.size, writer.write(segment.samples))
    }

    override fun close() {
        writer.close()
        voice.release()
    }

    companion object {
        /** The far side of a call is often faint. Raise it, but not so far that hiss becomes words. */
        internal fun louder(samples: FloatArray): FloatArray {
            val peak = samples.maxOfOrNull { abs(it) } ?: 0f
            if (peak < 0.001f || peak >= 0.3f) return samples
            val gain = minOf(0.6f / peak, 8f)
            return FloatArray(samples.size) { samples[it] * gain }
        }
    }
}
