package de.marcely.notifsyncer.overlay

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechPlanTest {

    private fun anna(text: String) = SpokenMessage("Anna", text)

    private fun speak(plan: SpeechPlan, vararg texts: String, history: List<String> = texts.toList()) =
        SpokenMessages.segments(texts.map(::anna), plan, joinTexts = true, history = history.map(::anna))

    private val english = SpeechPlan(listOf("en-US"), "en-US", detect = true)

    @Test
    fun ourWordsKeepTheirLanguage() {
        assertEquals(
            listOf(SpeechSegment("Anna says:"), SpeechSegment("Kommst du heute noch?", "de")),
            speak(english, "Kommst du heute noch?"),
        )
        assertEquals(
            listOf(SpeechSegment("Anna schrieb:"), SpeechSegment("Are you coming today?", "en")),
            speak(SpeechPlan(listOf("de-DE"), "de-DE", detect = true), "Are you coming today?"),
        )
    }

    @Test
    fun oneLanguageIsOnePiece() {
        assertEquals(listOf(SpeechSegment("Anna says: Are you there?. I am waiting")), speak(english, "Are you there?", "I am waiting"))
    }

    @Test
    fun eachMessageInItsLanguage() {
        assertEquals(
            listOf(
                SpeechSegment("Anna says:"),
                SpeechSegment("Ich bin gleich da.", "de"),
                SpeechSegment("See you in a minute"),
            ),
            speak(english, "Ich bin gleich da", "See you in a minute"),
        )
    }

    @Test
    fun shortTextsGoByWhatTheSenderWrote() {
        val history = listOf("Wo bist du denn?", "Hmm 🤔")
        assertEquals(
            listOf(SpeechSegment("Anna says:"), SpeechSegment("Hmm 🤔", "de")),
            speak(english, "Hmm 🤔", history = history),
        )
        // Unless the text itself speaks against it.
        assertEquals(listOf(SpeechSegment("Anna says: thanks")), speak(english, "thanks", history = history))
    }

    @Test
    fun languagesWithoutPhrasesGetEnglishOnes() {
        val italian = SpeechPlan(listOf("it-IT"), "it-IT", detect = true)
        assertEquals(
            listOf(SpeechSegment("Anna says:", "en"), SpeechSegment("Ciao, come stai?")),
            speak(italian, "Ciao, come stai?"),
        )
    }

    @Test
    fun linksAreNamedInTheTextsLanguage() {
        assertEquals(
            listOf(SpeechSegment("Anna says:"), SpeechSegment("Schau mal hier: ein Link zu example.com", "de")),
            speak(english, "Schau mal hier: https://example.com/x"),
        )
        assertEquals(
            listOf(SpeechSegment("Anna says:"), SpeechSegment("Ciao, guarda questo", "it"), SpeechSegment("a link to example.com")),
            speak(english, "Ciao, guarda questo https://example.com/x"),
        )
    }

    @Test
    fun switchedOffEverythingIsReadAsOne() {
        val off = SpeechPlan(listOf("en-US"), "en-US", detect = false)
        assertEquals(listOf(SpeechSegment("Anna says: Kommst du heute noch?")), speak(off, "Kommst du heute noch?"))
    }
}
