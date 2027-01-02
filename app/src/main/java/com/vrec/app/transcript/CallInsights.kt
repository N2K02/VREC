package com.vrec.app.transcript

import java.util.Locale

/** What a call was about, worked out on the phone from its transcript. */
data class CallInsights(
    val summary: List<String>,
    val topics: List<String>,
    val followUps: List<TranscriptLine>,
    val details: List<String>,
) {
    val isEmpty: Boolean get() = summary.isEmpty() && followUps.isEmpty() && details.isEmpty()
}

/**
 * Picks the sentences that say most, the ones that promise or ask for something, and the numbers
 * mentioned. It only ever quotes the call: it never writes a sentence nobody said.
 */
object CallInsightsReader {
    private const val MAX_SUMMARY = 3
    private const val MAX_FOLLOW_UPS = 5
    private const val MAX_DETAILS = 8
    private val nativeLogged = java.util.concurrent.atomic.AtomicBoolean()

    private val filler = (
        "the a an and or but if so of to in on at for from with by as is are was were be been am do does did done have has had " +
        "i you he she it we they me him her us them my your his its our their this that these those there here what who when where " +
        "why how which not no yes yeah yep ok okay oh ah um uh hmm hey hi hello bye goodbye please thanks thank well just like know " +
        "think mean really very can could will would should shall may might must gonna going go get got let see say said tell one two " +
        "right good fine great sure sorry then now also too all any some more much many out up down about into over again because " +
        "don t s m re ve ll d isn doesn didn won wouldn couldn can't i'm it's that's don't you're we're i'll i've " +
        "le la les un une des du de et ou mais donc or ni car a au aux en dans sur sous par pour avec sans ce cet cette ces mon ma mes " +
        "ton ta tes son sa ses notre votre leur leurs je tu il elle on nous vous ils elles me te se lui y qui que quoi dont ou est es " +
        "suis sommes etes sont etait ete etre ai as avons avez ont avait avoir fait faire dit dire va vais aller bien oui non merci " +
        "bonjour bonsoir allo alors voila bon ben euh pas plus tres tout tous toute c'est j'ai d'accord qu'il qu'elle n'est ca si " +
        "comme quand comment pourquoi ici la-bas aussi encore meme peu peut peux veux veut"
    ).split(' ').map(Transcript::plain).toSet()

    /** Someone will do something, or asks the other to. English and French, as callers here mix both. */
    private val promise = Regex(
        "\\b(i ?'?ll|i will|we ?'?ll|we will|i ?'?m going to|let me|remind me|don ?'?t forget|make sure|you need to|you have to|" +
        "can you|could you|please (send|call|bring|check|confirm|pay|email|give)|send me|call me|call you|call back|email me|" +
        "je vais|je te|je vous|on va|nous allons|n ?'?oublie|n ?'?oubliez|rappelle|rappelez|envoie|envoyez|peux-tu|pouvez-vous|" +
        "tu peux|vous pouvez|il faut|faut que)\\b")
    private val action = Regex(
        "\\b(send|call|bring|check|confirm|pay|email|give|meet|pick|book|sign|buy|come|visit|deliver|fix|order|transfer|text|remind|" +
        "forget|see|envoie|envoyer|envoyez|appeler|appelle|rappeler|rappelle|rappelez|apporter|apporte|verifier|verifie|confirmer|" +
        "confirme|payer|paye|donner|donne|venir|passer|passe|reserver|signer|acheter|livrer|oublie|oubliez|chercher|voir)\\w*\\b")
    private val moment = Regex(
        "\\b(today|tonight|tomorrow|monday|tuesday|wednesday|thursday|friday|saturday|sunday|next week|next month|this (morning|afternoon|evening|week)|" +
        "aujourd ?'?hui|ce soir|demain|lundi|mardi|mercredi|jeudi|vendredi|samedi|dimanche|semaine prochaine|mois prochain|cet apres-midi|" +
        "at \\d{1,2}([:.h]\\d{2})?|\\d{1,2} ?(am|pm|a\\.m\\.|p\\.m\\.|o'?clock)|\\d{1,2} ?h(eures?)?( ?\\d{2})?|\\d{1,2}:\\d{2})\\b")

    private val money = Regex("(?i)(?:(?:\\b(?:rs\\.?|mur|usd|eur|gbp)|[$€£₹])\\s?\\d(?:[\\d, .]*\\d)?|\\b\\d[\\d,. ]*\\s?(?:rupees|roupies|euros?|dollars?|pounds?|percent|pour cent|%))")
    private val phone = Regex("(?<![\\d.,])\\+?\\d[\\d -]{5,15}\\d(?![\\d,])")
    private val time = Regex("(?i)\\b(?:\\d{1,2}[:h]\\d{2}|\\d{1,2} ?(?:am|pm|a\\.m\\.|p\\.m\\.))(?!\\d)")
    private val email = Regex("[\\w.+-]+@[\\w-]+\\.[\\w.]+\\w")

    // Compile the Unicode boundaries once. Cache each sentence's normalized text,
    // token count and distinct words once per read rather than rescanning it for
    // topic scoring, summary ranking, and every candidate comparison.
    private val sentenceBoundary = Regex("(?<=[.!?…])(?<!\\b(?:Rs|Mr|Mrs|Ms|Dr)\\.)\\s+(?=\\S)")
    private val wordBoundary = Regex("[^\\p{L}\\p{N}'’-]+")
    private data class SentenceInfo(
        val line: TranscriptLine,
        val plain: String,
        val tokenCount: Int,
        val terms: Set<String>,
        val followUpScore: Int,
    )

    fun read(lines: List<TranscriptLine>): CallInsights {
        val counts = HashMap<String, Int>()
        val shown = HashMap<String, String>()
        val sentences = lines.flatMap(::sentences).map { line ->
            val tokens = words(line.text)
            tokens.forEach { (plain, original) ->
                counts[plain] = (counts[plain] ?: 0) + 1
                // Keep the first observed spelling exactly as before.
                if (plain !in shown) shown[plain] = original
            }
            val plain = Transcript.plain(line.text)
            SentenceInfo(line, plain, tokens.size, tokens.mapTo(linkedSetOf()) { it.first },
                followUpScore(plain))
        }
        val topics = counts.entries.filter { it.value >= 2 && it.key.length >= 4 }
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(5).map { shown.getValue(it.key) }
        // A concrete date/time is stronger evidence than an undated promise.
        // Prefer deadline-specific quotes, then present the chosen lines in call order.
        val followUps = sentences.withIndex().filter { it.value.followUpScore >= 2 }
            .distinctBy { it.value.plain }
            .sortedWith(compareByDescending<IndexedValue<SentenceInfo>> { it.value.followUpScore }.thenBy { it.index })
            .take(MAX_FOLLOW_UPS).sortedBy { it.index }.map { it.value.line }
        // Preserve JVM score arithmetic exactly; Rust only ranks bounded numeric rows.
        val scores = DoubleArray(sentences.size) { index ->
            sentences[index].takeIf { it.tokenCount >= 3 }?.let { score(it, counts) } ?: Double.NEGATIVE_INFINITY
        }
        val native = NativeInsightRanker.rank(sentences.map { it.terms }, scores)
        val picked = if (native != null) {
            if (native.isNotEmpty() && nativeLogged.compareAndSet(false, true)) {
                runCatching { com.vrec.app.Log.i("Call insights ranking backend: Rust") }
            }
            native.toList()
        } else sentences.indices.filter { scores[it].isFinite() }
            .sortedByDescending { scores[it] }
            .fold(emptyList<Int>()) { ranked, index ->
                if (ranked.size >= MAX_SUMMARY || ranked.any { similar(sentences[it].terms, sentences[index].terms) }) ranked
                else ranked + index
            }.sorted()
        val summary = picked.map { sentences[it].line.text }
        return CallInsights(summary, topics, followUps, details(lines.joinToString("\n") { it.text }))
    }

    /** One line for a list, never cut in the middle of a word. */
    fun headline(insights: CallInsights, max: Int = 110): String? {
        val text = insights.summary.firstOrNull() ?: return null
        if (text.length <= max) return text
        return text.take(max).substringBeforeLast(' ').trimEnd(',', ';', ':', ' ') + "…"
    }

    private fun sentences(line: TranscriptLine): List<TranscriptLine> =
        line.text.split(sentenceBoundary).map(String::trim).filter(String::isNotEmpty)
            .let { parts ->
                // Share the line's time out by length, so tapping a sentence lands near it.
                val total = parts.sumOf { it.length }.coerceAtLeast(1)
                var before = 0
                parts.map { part ->
                    val start = line.startMs + (line.endMs - line.startMs) * before / total
                    before += part.length
                    TranscriptLine(start, line.startMs + (line.endMs - line.startMs) * before / total, part)
                }
            }

    private fun words(text: String): List<Pair<String, String>> =
        text.split(wordBoundary).map { it.trim('\'', '’', '-') }
            .map { Transcript.plain(it.replace('’', '\'')) to it }
            .filter { (plain, _) -> plain.length >= 3 && plain !in filler && plain.any(Char::isLetter) }

    private fun score(info: SentenceInfo, counts: Map<String, Int>): Double {
        val own = info.terms
        if (own.isEmpty()) return 0.0
        val weight = own.sumOf { Math.log(1.0 + (counts[it] ?: 0)) }
        // Prefer full sentences, but don't let the longest one win just for its length.
        val base = weight / Math.sqrt(own.size.toDouble() + 2)
        return base + (if (moment.containsMatchIn(info.plain)) 0.4 else 0.0) +
            (if (money.containsMatchIn(info.line.text)) 0.4 else 0.0)
    }

    private fun followUpScore(plainText: String): Int {
        val plain = plainText.replace('’', '\'')
        if (!promise.containsMatchIn(plain) || !action.containsMatchIn(plain)) return 0
        return 2 + (if (moment.containsMatchIn(plain)) 1 else 0)
    }

    private fun similar(x: Set<String>, y: Set<String>): Boolean {
        if (x.isEmpty() || y.isEmpty()) return false
        val (small, large) = if (x.size <= y.size) x to y else y to x
        return small.count { it in large }.toDouble() / small.size > 0.7
    }

    private fun details(text: String): List<String> {
        val found = LinkedHashSet<String>()
        email.findAll(text).forEach { found += it.value.lowercase(Locale.ROOT) }
        val amounts = money.findAll(text).map { it.value.trim(' ', ',', '.') }.toList()
        found += amounts
        phone.findAll(text).map { it.value.trim() }
            .filter { number -> number.count(Char::isDigit) >= 7 && amounts.none { it.contains(number) } }
            .forEach { found += it }
        time.findAll(text).forEach { found += it.value.trim() }
        return found.take(MAX_DETAILS)
    }
}
