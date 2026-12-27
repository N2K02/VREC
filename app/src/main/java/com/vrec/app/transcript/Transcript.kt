package com.vrec.app.transcript

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** One stretch of speech and where it is in the recording. */
data class TranscriptLine(
    val startMs: Long, val endMs: Long, val text: String,
    /** What the speech model wrote, once somebody corrected it. */
    val heard: String? = null,
) {
    val corrected: Boolean get() = heard != null
}

/** What was said in one recording, written on this phone. Unfinished while [nextMs] is before the end. */
data class Transcript(
    val audioBytes: Long,
    val modelId: String,
    val language: String,
    val lines: List<TranscriptLine>,
    /** Everything before this point has been listened to; a stopped job goes on from here. */
    val nextMs: Long,
    val durationMs: Long,
    val complete: Boolean,
    val workMs: Long = 0L,
    val failure: String? = null,
) {
    val text: String get() = lines.joinToString(" ") { it.text }
    val progress: Float get() = when {
        complete -> 1f
        durationMs <= 0L -> 0f
        else -> (nextMs.toFloat() / durationMs).coerceIn(0f, 1f)
    }

    /** Case and accents don't matter, so "reunion" finds "réunion". */
    fun contains(query: String): Boolean = plain(text).contains(plain(query))

    /** The same transcript with one line put right. An empty line is taken out. */
    fun corrected(index: Int, text: String): Transcript {
        val line = lines[index]
        val right = text.trim().replace(Regex("\\s+"), " ")
        return when {
            right == line.text -> this
            right.isEmpty() -> copy(lines = lines.filterIndexed { i, _ -> i != index })
            else -> copy(lines = lines.mapIndexed { i, it ->
                if (i != index) it else line.copy(text = right, heard = (line.heard ?: line.text).takeIf { it != right })
            })
        }
    }

    /** Plain text to copy or share, with times. */
    fun export(): String = lines.joinToString("\n") { "[${clock(it.startMs)}] ${it.text}" }

    fun toJson(): String = JSONObject()
        .put("schema", SCHEMA).put("audioBytes", audioBytes).put("model", modelId).put("language", language)
        .put("nextMs", nextMs).put("durationMs", durationMs).put("complete", complete).put("workMs", workMs)
        .put("failure", failure ?: JSONObject.NULL)
        .put("lines", JSONArray().apply {
            lines.forEach { put(JSONArray().put(it.startMs).put(it.endMs).put(it.text).apply { it.heard?.let(::put) }) }
        }).toString()

    companion object {
        private const val SCHEMA = 1

        fun fromJson(text: String): Transcript? = runCatching {
            val json = JSONObject(text)
            check(json.getInt("schema") == SCHEMA)
            val lines = json.getJSONArray("lines")
            Transcript(
                audioBytes = json.getLong("audioBytes"), modelId = json.getString("model"),
                language = json.getString("language"),
                lines = (0 until lines.length()).map { i ->
                    lines.getJSONArray(i).let { TranscriptLine(it.getLong(0), it.getLong(1), it.getString(2), if (it.length() > 3) it.getString(3) else null) }
                },
                nextMs = json.getLong("nextMs"), durationMs = json.getLong("durationMs"),
                complete = json.getBoolean("complete"), workMs = json.optLong("workMs"),
                failure = json.optString("failure").takeIf { it.isNotEmpty() && it != "null" },
            )
        }.getOrNull()

        internal fun plain(text: String): String = java.text.Normalizer
            .normalize(text.lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD)
            .replace(ACCENTS, "")
        private val ACCENTS = Regex("\\p{Mn}+")

        fun clock(ms: Long): String {
            val seconds = ms / 1000
            return if (seconds >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
        }
    }
}

/** Tidies what the speech model writes. On noise it can invent captions or repeat itself. */
internal object TranscriptText {
    /** Sounds, not speech: "[Music]", "(phone rings)", "♪". */
    private val sounds = Regex("\\[[^\\]]*\\]|\\([^)]*\\)|\\*[^*]*\\*|[♪♫]+")
    /** Captions the model learned from videos and writes over silence. */
    private val invented = listOf("thanks for watching", "thank you for watching", "please subscribe",
        "sous-titres realises", "sous-titrage", "subtitles by", "amara.org")

    /** The spoken words, or nothing when the model heard none. */
    fun clean(raw: String): String {
        val text = sounds.replace(raw, " ").replace(Regex("\\s+"), " ").trim()
        if (text.none(Char::isLetterOrDigit)) return ""
        val plain = Transcript.plain(text)
        if (text.length < 80 && invented.any(plain::contains)) return ""
        return unloop(text)
    }

    /** "I know I know I know I know I know" is a stuck model; two in a row is how people talk. */
    internal fun unloop(text: String): String {
        val words = text.split(' ')
        val out = ArrayList<String>(words.size)
        var i = 0
        while (i < words.size) {
            var skipped = false
            for (size in 1..minOf(8, (words.size - i) / 4)) {
                val phrase = words.subList(i, i + size).map(::bare)
                var times = 1
                while (i + (times + 1) * size <= words.size &&
                    words.subList(i + times * size, i + (times + 1) * size).map(::bare) == phrase) times++
                if (times >= 4) {
                    repeat(2 * size) { out += words[i + it] }
                    i += times * size
                    skipped = true
                    break
                }
            }
            if (!skipped) out += words[i++]
        }
        return out.joinToString(" ")
    }

    private fun bare(word: String) = word.lowercase(Locale.ROOT).trim { !it.isLetterOrDigit() }
}
