package com.vrec.app.transcript

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.sqrt

/** Writes down Kreol Morisien with the model the person imported. Runs without internet. */
internal class KreolWriter(folder: File, threads: Int) : SpeechWriter {
    private val letters = checkNotNull(KreolLetters.parse(File(folder, KreolFiles.LETTERS).readText())) { "Unusable letters file" }
    // The word file only improves the result, so a problem with it must not cost the transcript.
    private val words = File(folder, KreolFiles.WORDS).takeIf { it.isFile }?.let { runCatching { KreolWords.read(it) }.getOrNull() }
    private val decoder = KreolDecoder(letters, words)
    private val environment = OrtEnvironment.getEnvironment()
    private val session: OrtSession = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(threads)
        options.setInterOpNumThreads(1)
        // Stretches of speech differ in length, so memory kept for the last one is mostly wasted.
        options.setMemoryPatternOptimization(false)
        options.setCPUArenaAllocator(false)
        // Saves about 150 MB and costs next to no time.
        options.addConfigEntry("session.disable_prepacking", "1")
        environment.createSession(File(folder, KreolFiles.MODEL).path, options)
    }

    override fun write(samples: FloatArray): String {
        if (samples.size < SHORTEST) return ""
        val input = OnnxTensor.createTensor(environment, FloatBuffer.wrap(evened(samples)), longArrayOf(1, samples.size.toLong()))
        input.use {
            session.run(mapOf(session.inputNames.first() to input)).use { result ->
                val output = result[0] as OnnxTensor
                val (_, frames, signs) = output.info.shape
                check(signs == letters.size.toLong()) { "The model and its letters don't belong together" }
                val scores = FloatArray((frames * signs).toInt()).also { output.floatBuffer.get(it) }
                return decoder.decode(scores, frames.toInt()).replaceFirstChar(Char::uppercaseChar)
            }
        }
    }

    override fun close() = session.close()

    companion object {
        /** A tenth of a second; the model can't use less. */
        private const val SHORTEST = SpeechSamples.RATE / 10

        /** The loudness the model was trained with: centred on zero, average strength one. */
        internal fun evened(samples: FloatArray): FloatArray {
            val mean = samples.sumOf { it.toDouble() } / samples.size
            val strength = sqrt(samples.sumOf { (it - mean) * (it - mean) } / samples.size + 1e-7)
            return FloatArray(samples.size) { ((samples[it] - mean) / strength).toFloat() }
        }
    }
}
