package com.vrec.app.transcript

import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.util.zip.GZIPInputStream
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow

/**
 * Which Kreol words exist and which usually follow each other, so "mo pe ale" wins over sounds that
 * only resemble it. Made from Kreol texts and a spelling list, and imported next to the speech model.
 */
internal class KreolWords private constructor(
    /** How much the words count against the sounds, and what each finished word earns. */
    val weight: Double, val bonus: Double,
    private val ids: Map<String, Int>, private val counts: IntArray,
    private val pairs: Follows, private val triples: Follows,
) {
    private val size = counts.size.toLong()
    private val total = counts.sumOf { it.toLong() }.toDouble()

    /** Unknown words (names, French, English) get [UNKNOWN]. */
    fun id(word: String): Int = ids[word] ?: UNKNOWN

    /** How likely [word] is after [before] and [last], as a natural logarithm. */
    fun score(before: Int, last: Int, word: Int, letters: Int): Double {
        var p = if (word != UNKNOWN) counts[word] / (total + size)
            else size / (total + size) * 1e-3 * 0.12.pow(max(letters - 2, 0))
        p = max(p, 1e-30)
        if (last != UNKNOWN) {
            p = pairs.blend(last.toLong(), size, word, p)
            if (before != UNKNOWN) p = triples.blend(before * size + last, size, word, p)
        }
        return ln(p)
    }

    /** Sorted keys: everything that follows the same words stands together. */
    private class Follows(private val keys: LongArray, counts: IntArray) {
        private val sums = LongArray(keys.size + 1).also { for (i in counts.indices) it[i + 1] = it[i] + counts[i] }

        /** Witten-Bell: trust what was seen after these words as much as it was seen, and [p] for the rest. */
        fun blend(history: Long, size: Long, word: Int, p: Double): Double {
            val from = place(history * size)
            val to = place((history + 1) * size)
            if (from == to) return p
            val at = if (word == UNKNOWN) -1 else keys.binarySearch(history * size + word, from, to)
            val seen = if (at >= 0) sums[at + 1] - sums[at] else 0L
            val kinds = to - from
            return (seen + kinds * p) / (sums[to] - sums[from] + kinds)
        }

        private fun place(key: Long): Int = keys.binarySearch(key).let { if (it < 0) -it - 1 else it }
    }

    companion object {
        const val UNKNOWN = -1
        const val START = 0
        private const val MAGIC = "VKLM1"
        private const val MAX_WORDS = 200_000
        private const val MAX_ROWS = 5_000_000

        /** Throws [IOException] when this isn't a complete Kreol word file. */
        fun read(file: File): KreolWords = file.inputStream().use { raw ->
            DataInputStream(GZIPInputStream(raw, 64 * 1024).buffered(64 * 1024)).use(::read)
        }

        private fun read(input: DataInputStream): KreolWords {
            val magic = ByteArray(MAGIC.length).also(input::readFully)
            if (String(magic, Charsets.US_ASCII) != MAGIC) throw IOException("Not a Kreol word file")
            val weight = input.readFloat().toDouble()
            val bonus = input.readFloat().toDouble()
            val size = input.readInt()
            if (size !in 2..MAX_WORDS || weight !in 0.0..5.0 || bonus !in -20.0..20.0) throw IOException("Unusable Kreol word file")
            val counts = IntArray(size)
            val ids = HashMap<String, Int>(size * 2)
            for (i in 0 until size) {
                val word = ByteArray(input.readUnsignedByte()).also(input::readFully)
                ids[String(word, Charsets.UTF_8)] = i
                counts[i] = input.number().toInt()
            }
            return KreolWords(weight, bonus, ids, counts, input.follows(), input.follows())
        }

        private fun DataInputStream.follows(): Follows {
            val rows = number()
            if (rows > MAX_ROWS) throw IOException("Unusable Kreol word file")
            val keys = LongArray(rows.toInt())
            val counts = IntArray(rows.toInt())
            var last = 0L
            for (i in keys.indices) {
                last += number()
                keys[i] = last
                counts[i] = number().toInt()
            }
            return Follows(keys, counts)
        }

        private fun DataInputStream.number(): Long {
            var value = 0L
            var shift = 0
            while (shift < 63) {
                val part = read()
                if (part < 0) throw EOFException()
                value = value or ((part and 127).toLong() shl shift)
                if (part < 128) return value
                shift += 7
            }
            throw IOException("Unusable Kreol word file")
        }
    }
}
