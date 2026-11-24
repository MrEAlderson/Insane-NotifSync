package de.marcely.notifsyncer.overlay

import de.marcely.notifsyncer.overlay.ui.SpokenEmojis
import org.junit.Assert.assertEquals
import org.junit.Test

class SpokenEmojisTest {

    private fun check(spoken: String, expected: String, languages: List<String> = listOf("en-US")) =
        assertEquals(spoken, expected, SpokenEmojis.replace(spoken, languages))

    @Test
    fun englishNamesBeforeTrigger() {
        check("see you soon happy emoji", "see you soon 😊")
        check("thumbs up emoji", "👍")
        check("thumbs down emoji", "👎")
        check("red heart emoji", "❤️")
        check("laughing smiley", "😂")
    }

    @Test
    fun germanIncludingMisheardAndInflectedWords() {
        check("bis gleich glücklich emoji", "bis gleich 😊")
        check("glücker Emoji", "😊")
        check("glücklicher Emoji", "😊")
        check("lachendes Smiley", "😂")
        check("Daumen hoch Emoji", "👍")
        check("Daumen runter Emoji", "👎")
        check("ein Herz Emoji für dich", "ein ❤️ für dich")
    }

    @Test
    fun nameAfterTrigger() {
        check("te quiero emoji de corazón", "te quiero ❤️", listOf("es-ES"))
        // Both neighbours are names: French puts it after "emoji", English before.
        check("merci emoji coeur", "merci ❤️", listOf("fr-FR"))
        check("thanks emoji heart", "🙏 heart", listOf("en-US"))
        check("grazie emoji cuore", "grazie ❤️", listOf("it-IT"))
    }

    @Test
    fun otherLanguages() {
        check("dank je duim omhoog emoji", "dank je 👍")
        check("dzięki serce emoji", "dzięki ❤️")
        check("спасибо сердце эмодзи", "спасибо ❤️")
        check("teşekkürler kalp emoji", "teşekkürler ❤️")
    }

    @Test
    fun ordinaryWordsStayText() {
        check("I love you", "I love you")
        check("good morning, ok?", "good morning, ok?")
        check("ich bin glücklich", "ich bin glücklich")
        check("send me an emoji", "send me an emoji")
    }

    @Test
    fun severalInOneMessage() {
        check("happy emoji and heart emoji", "😊 and ❤️")
    }

    @Test
    fun punctuationIsTidied() {
        check("see you, happy emoji.", "see you, 😊.")
    }
}
