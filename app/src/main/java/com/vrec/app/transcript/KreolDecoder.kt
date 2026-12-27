package com.vrec.app.transcript

import kotlin.math.exp
import kotlin.math.ln1p

/** The signs the Kreol model writes with, in its own order. Its first one means "nothing new". */
internal class KreolLetters private constructor(private val signs: List<String>) {
    val size: Int get() = signs.size
    /** A letter, a space, or null for a place the model never uses. */
    fun at(index: Int): Char? = signs[index].singleOrNull()

    companion object {
        /** Reads tokens.txt: one sign and its number on each line. Null when it isn't the Kreol model's. */
        fun parse(text: String): KreolLetters? {
            val signs = text.lines().filter { it.isNotBlank() }.mapIndexed { index, line ->
                val sign = line.substringBeforeLast(' ', "")
                if (sign.isEmpty() || line.substringAfterLast(' ').trim().toIntOrNull() != index) return null
                if (sign == "▁") " " else sign
            }
            val usable = signs.size in 20..200 && signs[0] == "<s>" && " " in signs && ('a'..'z').all { it.toString() in signs }
            return if (usable) KreolLetters(signs) else null
        }
    }
}

/**
 * Turns the model's guesses for each 20 ms into text. It keeps the most promising readings side by
 * side and lets [words] choose between ones that sound alike.
 */
internal class KreolDecoder(private val letters: KreolLetters, private val words: KreolWords?, private val width: Int = 24) {
    /** A reading so far. The same text is always the same node, so its two endings can be added up. */
    private inner class Node(val letter: Char, val parent: Node?) {
        private val next = HashMap<Char, Node>(4)
        /** Words finished before the one being written. */
        var before = KreolWords.START
        var last = KreolWords.START
        var score = 0.0

        fun then(letter: Char): Node = next.getOrPut(letter) {
            Node(letter, this).also { node ->
                node.before = before; node.last = last; node.score = score
                if (letter == ' ') node.finishWord(this)
            }
        }

        fun finishWord(end: Node) {
            val words = words ?: return
            val word = StringBuilder()
            var at: Node? = end
            while (at != null && at.parent != null && at.letter != ' ') { word.append(at.letter); at = at.parent }
            // "mo'nn" counts as the two words it stands for.
            pieces(word.reverse().toString()).forEach { piece ->
                val id = words.id(piece)
                score += words.weight * words.score(before, last, id, piece.length) + words.bonus
                before = last
                last = id
            }
        }

        /** The score once the last word is finished too. */
        fun finalScore(): Double = if (parent == null || letter == ' ') score else then(' ').score

        fun text(): String {
            val out = StringBuilder()
            var at: Node? = this
            while (at != null && at.parent != null) { out.append(at.letter); at = at.parent }
            return out.reverse().toString().trim()
        }
    }

    /** The chance of a reading, split by whether it just ended in silence or in its last letter. */
    private class Chance { var silent = NONE; var spoken = NONE; val both: Double get() = add(silent, spoken) }

    /** [scores] holds [frames] rows with one raw score per sign. */
    fun decode(scores: FloatArray, frames: Int): String {
        val size = letters.size
        require(scores.size == frames * size)
        var beam = mapOf(Node(' ', null) to Chance().apply { silent = 0.0 })
        val row = DoubleArray(size)
        for (frame in 0 until frames) {
            var sum = NONE
            for (i in 0 until size) { row[i] = scores[frame * size + i].toDouble(); sum = add(sum, row[i]) }
            for (i in 0 until size) row[i] -= sum
            val best = (0 until size).maxBy { row[it] }
            val likely = (0 until size).filter { it == best || row[it] > CUT }
            val grown = LinkedHashMap<Node, Chance>(beam.size * 4)
            for ((node, chance) in beam) {
                val both = chance.both
                for (index in likely) {
                    val p = row[index]
                    if (index == 0) {
                        grown.getOrPut(node, ::Chance).run { silent = add(silent, both + p) }
                        continue
                    }
                    val letter = letters.at(index) ?: continue
                    val repeated = node.parent != null && node.letter == letter
                    // Without a pause in between, the same letter is just held longer.
                    if (repeated) grown.getOrPut(node, ::Chance).run { spoken = add(spoken, chance.spoken + p) }
                    if (letter == ' ' && (node.parent == null || node.letter == ' ')) continue
                    val from = if (repeated) chance.silent else both
                    if (from > NONE) grown.getOrPut(node.then(letter), ::Chance).run { spoken = add(spoken, from + p) }
                }
            }
            if (grown.isEmpty()) continue
            beam = if (grown.size <= width) grown else grown.entries
                .sortedByDescending { it.value.both + it.key.score }.take(width).associate { it.key to it.value }
        }
        return beam.entries.maxBy { it.value.both + it.key.finalScore() }.key.text()
    }

    companion object {
        private const val NONE = -1e9
        /** Signs less likely than this (about 1 in 150) are not worth following. */
        private const val CUT = -5.0

        private fun add(a: Double, b: Double): Double {
            val high = maxOf(a, b)
            val low = minOf(a, b)
            return if (low <= NONE || high - low > 40) high else high + ln1p(exp(low - high))
        }

        /** The words as the word file knows them: no accents, no apostrophes. */
        internal fun pieces(text: String): List<String> =
            Transcript.plain(text).split(notWord).filter(String::isNotEmpty)
        private val notWord = Regex("[^a-z0-9]+")
    }
}
