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

/** What the writer needs from a speech model. */
internal interface Speech : AutoCloseable {
    class Heard(val startSample: Long, val endSample: Long, val text: String)

    val speaking: Boolean
    val nothingWaiting: Boolean
    fun reset()
    fun listen(samples: FloatArray)
    fun finish()
    fun next(): Heard?
}

/** Listens to 16 kHz audio and hands back what was said, stretch by stretch. Runs without internet. */
internal class SpeechEngine(folder: File, model: TranscriptModel, language: String, threads: Int) : Speech {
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
    private val voice = Vad(config = VadModelConfig(
        sileroVadModelConfig = SileroVadModelConfig(
            model = File(folder, TranscriptModel.VOICE.name).path,
            threshold = 0.4f, minSilenceDuration = 0.5f, minSpeechDuration = 0.25f,
            // Whisper listens to at most 30 seconds at a time.
            windowSize = 512, maxSpeechDuration = 20f,
        ),
        sampleRate = SpeechSamples.RATE, numThreads = 1,
    ))

    override val speaking: Boolean get() = voice.isSpeechDetected()
    override val nothingWaiting: Boolean get() = voice.empty()

    /** A new recording. */
    override fun reset() { voice.clear(); voice.reset() }

    override fun listen(samples: FloatArray) = voice.acceptWaveform(samples)

    /** No more audio is coming. */
    override fun finish() = voice.flush()

    /** The next finished stretch of speech, written down; null when there is none waiting. */
    override fun next(): Speech.Heard? {
        if (voice.empty()) return null
        val segment = voice.front()
        voice.pop()
        val start = segment.start.toLong()
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(louder(segment.samples), SpeechSamples.RATE)
            recognizer.decode(stream)
            return Speech.Heard(start, start + segment.samples.size, recognizer.getResult(stream).text)
        } finally {
            stream.release()
        }
    }

    override fun close() {
        recognizer.release()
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
