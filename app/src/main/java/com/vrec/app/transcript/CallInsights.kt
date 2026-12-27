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
        "comme quand comment pourquoi ici la-bas aussi encore meme peu peut peux veux veut " +
        "mo to li nou zot mwa twa so inn nn pe ti pou ki ek be sa bann enn dan lor ar avek kouma koumsa wi we ena pena kan kot kifer " +
        "akoz parski apre deza ankor zis zafer kapav bizin fer dir ale vini laba ayo alo bonzour mersi korek dakor selman mem tousala " +
        "kone krwar koumadir pas les sann lakot tan met gagn kitsoz sakenn sirman bonswar"
    ).split(' ').map(Transcript::plain).toSet()

    /** Someone will do something, or asks the other to. English, French and Kreol, as callers here mix them. */
    private val promise = Regex(
        "\\b(i ?'?ll|i will|we ?'?ll|we will|i ?'?m going to|let me|remind me|don ?'?t forget|make sure|you need to|you have to|" +
        "can you|could you|please (send|call|bring|check|confirm|pay|email|give)|send me|call me|call you|call back|email me|" +
        "je vais|je te|je vous|on va|nous allons|n ?'?oublie|n ?'?oubliez|rappelle|rappelez|envoie|envoyez|peux-tu|pouvez-vous|" +
        "tu peux|vous pouvez|il faut|faut que|mo pou|mo ava|nou pou|nou ava|to kapav|ou kapav|zot kapav|to bizin|ou bizin|mo bizin|nou bizin|" +
        "pa bliye|fode|rapel mwa|avoy mwa|telefonn mwa|sonn mwa|donn mwa|les mo)\\b")
    private val action = Regex(
        "\\b(send|call|bring|check|confirm|pay|email|give|meet|pick|book|sign|buy|come|visit|deliver|fix|order|transfer|text|remind|" +
        "forget|see|envoie|envoyer|envoyez|appeler|appelle|rappeler|rappelle|rappelez|apporter|apporte|verifier|verifie|confirmer|" +
        "confirme|payer|paye|donner|donne|venir|passer|passe|reserver|signer|acheter|livrer|oublie|oubliez|chercher|voir|" +
        "avoy|anvoy|telefonn|sonn|rapel|amenn|verifie|konfirm|pey|donn|vini|pase|rezerv|aste|livre|bliye|zwenn)\\w*\\b")
    private val moment = Regex(
        "\\b(today|tonight|tomorrow|monday|tuesday|wednesday|thursday|friday|saturday|sunday|next week|next month|this (morning|afternoon|evening|week)|" +
        "aujourd ?'?hui|ce soir|demain|lundi|mardi|mercredi|jeudi|vendredi|samedi|dimanche|semaine prochaine|mois prochain|cet apres-midi|" +
        "zordi|aswar|dime|demin|lindi|merkredi|zedi|vandredi|samdi|dimans|semenn prosin|mwa prosin|taler|gramatin|tanto|" +
        "" +
        "at \\d{1,2}([:.h]\\d{2})?|\\d{1,2} ?(am|pm|a\\.m\\.|p\\.m\\.|o'?clock)|\\d{1,2} ?h(eures?)?( ?\\d{2})?|\\d{1,2}:\\d{2})\\b")

    private val money = Regex("(?i)(?:(?:\\b(?:rs\\.?|mur|usd|eur|gbp)|[$€£₹])\\s?\\d(?:[\\d, .]*\\d)?|\\b\\d[\\d,. ]*\\s?(?:rupees|roupies|euros?|dollars?|pounds?|percent|pour cent|%))")
    private val phone = Regex("(?<![\\d.,])\\+?\\d[\\d -]{5,15}\\d(?![\\d,])")
    private val time = Regex("(?i)\\b(?:\\d{1,2}[:h]\\d{2}|\\d{1,2} ?(?:am|pm|a\\.m\\.|p\\.m\\.))(?!\\d)")
    private val email = Regex("[\\w.+-]+@[\\w-]+\\.[\\w.]+\\w")

    fun read(lines: List<TranscriptLine>): CallInsights {
        val sentences = lines.flatMap(::sentences)
        val counts = HashMap<String, Int>()
        val shown = HashMap<String, String>()
        sentences.forEach { s ->
            words(s.text).forEach { (plain, original) ->
                counts[plain] = (counts[plain] ?: 0) + 1
                // Keep the capital letter of a name rather than one from the start of a sentence.
                if (plain !in shown) shown[plain] = original
            }
        }
        val topics = counts.entries.filter { it.value >= 2 && it.key.length >= 4 }
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(5).map { shown.getValue(it.key) }
        val followUps = sentences.filter { followUpScore(it.text) >= 2 }
            .distinctBy { Transcript.plain(it.text) }.take(MAX_FOLLOW_UPS)
        val summary = sentences.withIndex()
            .filter { words(it.value.text).size >= 3 }
            .map { (index, s) -> index to score(s.text, counts) }
            .sortedByDescending { it.second }
            .fold(emptyList<Int>()) { picked, (index, _) ->
                if (picked.size >= MAX_SUMMARY || picked.any { similar(sentences[it].text, sentences[index].text) }) picked
                else picked + index
            }.sorted().map { sentences[it].text }
        return CallInsights(summary, topics, followUps, details(lines.joinToString("\n") { it.text }))
    }

    /** One line for a list, never cut in the middle of a word. */
    fun headline(insights: CallInsights, max: Int = 110): String? {
        val text = insights.summary.firstOrNull() ?: return null
        if (text.length <= max) return text
        return text.take(max).substringBeforeLast(' ').trimEnd(',', ';', ':', ' ') + "…"
    }

    private fun sentences(line: TranscriptLine): List<TranscriptLine> =
        line.text.split(Regex("(?<=[.!?…])(?<!\\b(?:Rs|Mr|Mrs|Ms|Dr)\\.)\\s+(?=\\S)")).map(String::trim).filter(String::isNotEmpty)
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
        text.split(Regex("[^\\p{L}\\p{N}'’-]+")).map { it.trim('\'', '’', '-') }
            .map { Transcript.plain(it.replace('’', '\'')) to it }
            .filter { (plain, _) -> plain.length >= 3 && plain !in filler && plain.any(Char::isLetter) }

    private fun score(text: String, counts: Map<String, Int>): Double {
        val own = words(text).map { it.first }.distinct()
        if (own.isEmpty()) return 0.0
        val weight = own.sumOf { Math.log(1.0 + (counts[it] ?: 0)) }
        // Prefer full sentences, but don't let the longest one win just for its length.
        val base = weight / Math.sqrt(own.size.toDouble() + 2)
        val plain = Transcript.plain(text)
        return base + (if (moment.containsMatchIn(plain)) 0.4 else 0.0) + (if (money.containsMatchIn(text)) 0.4 else 0.0)
    }

    private fun followUpScore(text: String): Int {
        val plain = Transcript.plain(text).replace('’', '\'')
        if (!promise.containsMatchIn(plain) || !action.containsMatchIn(plain)) return 0
        return 2 + (if (moment.containsMatchIn(plain)) 1 else 0)
    }

    private fun similar(a: String, b: String): Boolean {
        val x = words(a).map { it.first }.toSet()
        val y = words(b).map { it.first }.toSet()
        if (x.isEmpty() || y.isEmpty()) return false
        return x.intersect(y).size.toDouble() / minOf(x.size, y.size) > 0.7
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
