package com.vrec.app.transcript

import android.content.Context
import com.vrec.app.recording.RecordingStore
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Saves the Kreol lines somebody corrected, each with its bit of sound, to train a better model.
 * Only the person can start this, and only into a file they choose.
 */
internal object TranscriptTraining {
    data class Count(val lines: Int, val calls: Int)

    fun count(context: Context): Count = corrected(context).map { it.second.size }.toList().let { Count(it.sum(), it.size) }

    private fun corrected(context: Context) = RecordingStore.list(context).asSequence().mapNotNull { recording ->
        TranscriptStore.read(context, recording.file)?.takeIf { it.language == SpokenLanguage.KREOL.code }
            ?.lines?.filter { it.corrected && it.endMs - it.startMs <= LONGEST_MS }?.takeIf { it.isNotEmpty() }
            ?.let { recording.file to it }
    }

    /** Returns how many lines were saved. The names of the clips say nothing about who called or when. */
    fun export(context: Context, output: OutputStream): Int {
        val table = StringBuilder("file_name,transcription\n")
        var saved = 0
        ZipOutputStream(output.buffered()).use { zip ->
            corrected(context).forEach { (audio, lines) ->
                val cutter = ClipCutter(lines.map { it.startMs - PADDING_MS to it.endMs + PADDING_MS }) { index, samples ->
                    val name = "clip_%05d.wav".format(java.util.Locale.ROOT, ++saved)
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(wav(samples))
                    zip.closeEntry()
                    table.append(name).append(',').append(quoted(lines[index].text)).append('\n')
                }
                RecordingAudio(audio).read(0L) { first, samples -> cutter.add(first, samples); !cutter.finished }
                cutter.finish()
            }
            zip.putNextEntry(ZipEntry("metadata.csv"))
            zip.write(table.toString().toByteArray())
            zip.closeEntry()
        }
        return saved
    }

    internal fun quoted(text: String): String = "\"" + text.replace("\"", "\"\"") + "\""

    /** One channel, 16 bits, at the rate the speech model listens to. */
    internal fun wav(samples: FloatArray): ByteArray {
        val bytes = samples.size * 2
        val buffer = ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(SpeechSamples.RATE).putInt(SpeechSamples.RATE * 2).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(bytes)
        samples.forEach { buffer.putShort((it.coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort()) }
        return ByteArrayOutputStream(buffer.capacity()).apply { write(buffer.array()) }.toByteArray()
    }

    private const val PADDING_MS = 150L
    private const val LONGEST_MS = 25_000L
}

/** Cuts [windows] (from and to, in milliseconds) out of audio that arrives in chunks. */
internal class ClipCutter(windows: List<Pair<Long, Long>>, private val done: (index: Int, samples: FloatArray) -> Unit) {
    private class Clip(val index: Int, val from: Long, val to: Long) { val parts = ArrayList<FloatArray>() }
    private val waiting = windows.mapIndexed { index, (from, to) -> Clip(index, at(from.coerceAtLeast(0)), at(to)) }
        .sortedBy { it.from }.toMutableList()
    private var position = -1L

    val finished: Boolean get() = waiting.isEmpty()

    /** [firstMs] is the time of the first sample of the whole reading, the same on every call. */
    fun add(firstMs: Long, samples: FloatArray) {
        if (position < 0) position = at(firstMs)
        val end = position + samples.size
        for (clip in waiting) {
            if (clip.from >= end) break
            val from = maxOf(clip.from, position)
            val to = minOf(clip.to, end)
            if (from < to) clip.parts += samples.copyOfRange((from - position).toInt(), (to - position).toInt())
        }
        position = end
        hand { it.to <= end }
    }

    /** The recording is over: a clip that reaches past its end is kept as far as it goes. */
    fun finish() = hand { true }

    private fun hand(ready: (Clip) -> Boolean) {
        val (over, rest) = waiting.partition(ready)
        if (over.isEmpty()) return
        waiting.clear()
        waiting += rest
        over.filter { it.parts.isNotEmpty() }.forEach { clip ->
            val all = FloatArray(clip.parts.sumOf { it.size })
            var at = 0
            clip.parts.forEach { it.copyInto(all, at); at += it.size }
            done(clip.index, all)
        }
    }

    private fun at(ms: Long) = ms * SpeechSamples.RATE / 1000
}
