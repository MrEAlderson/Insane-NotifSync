package de.marcely.notifsyncer.overlay

import de.marcely.notifsyncer.overlay.stt.LanguageRules
import de.marcely.notifsyncer.overlay.stt.MultilingualGoogleEngine
import org.junit.Assert.assertEquals
import org.junit.Test

class LanguageDetectionTest {

    @Test
    fun aSingleWordKeepsTheExpectedLanguage() {
        assertEquals("de", LanguageRules.choose(mapOf("en" to 0.99f, "de" to 0.01f), "de", 600))
    }

    @Test
    fun aShortSentenceNeedsAVerySureDetector() {
        assertEquals("de", LanguageRules.choose(mapOf("en" to 0.9f, "de" to 0.1f), "de", 1500))
        assertEquals("en", LanguageRules.choose(mapOf("en" to 0.97f, "de" to 0.03f), "de", 1500))
    }

    @Test
    fun longerSpeechFollowsTheDetector() {
        assertEquals("en", LanguageRules.choose(mapOf("en" to 0.6f, "de" to 0.4f), "de", 4000))
    }

    @Test
    fun aPhraseHeardTwiceAtASeamIsKeptOnce() {
        assertEquals(
            "ich komme gleich nach Hause",
            MultilingualGoogleEngine.joinPieces(listOf("ich komme gleich", "komme gleich nach Hause"), false)
        )
        assertEquals("very very good", MultilingualGoogleEngine.joinPieces(listOf("very", "very good"), false))
    }
}
