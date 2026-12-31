package com.vrec.app.transcript

import org.junit.Assert.*
import org.junit.Test

class CallInsightsAdaptiveTest {
    private fun line(i: Int, text: String) = TranscriptLine(i * 1000L, (i + 1) * 1000L, text)

    @Test fun datedActionsSurviveTheFiveQuoteLimitInCallOrder() {
        val lines = listOf(
            "Can you send the invoice.",
            "Can you call the workshop.",
            "Please bring the documents.",
            "Could you check the account.",
            "Please confirm the arrangement.",
            "Je vais envoyer le dossier demain.",
            "I will call the customer on Friday.",
            "The weather tomorrow will be sunny.",
        ).mapIndexed(::line)
        val result = CallInsightsReader.read(lines)
        assertEquals(listOf(lines[0], lines[1], lines[2], lines[5], lines[6]), result.followUps)
        assertTrue(result.summary.all { quote -> lines.any { it.text == quote } })
        assertTrue(result.followUps.none { "weather" in it.text })
    }

    @Test fun repeatedUnicodeTermsAndAbbreviationsKeepExactQuotedText() {
        val lines = listOf(
            line(0, "Dr. Émile vérifie le dossier rénovation."),
            line(1, "Le dossier rénovation confirme les fenêtres."),
            line(2, "Je vais appeler Émile demain."),
            line(3, "The windows and renovation are confirmed."),
            line(4, "Dr. Émile vérifie le dossier rénovation."),
        )
        val read = CallInsightsReader.read(lines)
        assertTrue(read.topics.contains("Émile"))
        assertTrue(read.topics.contains("dossier"))
        assertTrue(read.topics.contains("rénovation"))
        assertTrue(read.summary.all { quote -> lines.any { it.text == quote } })
        assertEquals(1, read.followUps.size)
        assertEquals(lines[2], read.followUps.single())
    }

    @Test fun longRepeatedCallStillReturnsBoundedDistinctVerbatimInsights() {
        val lines = List(300) { i ->
            line(i, if (i % 2 == 0) "The workshop agreed to replace the damaged window."
                else "The invoice confirms the window and delivery cost.")
        }
        val result = CallInsightsReader.read(lines)
        assertEquals(result.summary.distinct(), result.summary)
        assertTrue(result.summary.size in 1..3)
        assertTrue(result.topics.size <= 5)
        assertTrue(result.followUps.isEmpty())
        assertTrue(result.summary.all { quote -> lines.any { it.text == quote } })
    }
}
