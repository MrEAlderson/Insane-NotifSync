package de.marcely.notifsyncer.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TextLanguageTest {

    private fun check(language: String, vararg texts: String, expected: List<String> = listOf("en")) =
        texts.forEach { assertEquals(it, language, TextLanguage.detect(it, expected)) }

    @Test
    fun chatMessagesInOtherLanguages() {
        check("de", "Kommst du heute Abend noch vorbei?", "Ich bin gleich da", "Wo bist du?", "Alles klar, bis später", "Danke schön")
        check("fr", "Je suis en retard, désolé", "Tu viens ce soir ?", "Merci beaucoup")
        check("es", "¿Dónde estás? Te estoy esperando", "Hola, qué tal")
        check("it", "Ciao, come stai? Ci vediamo domani")
        check("pt", "Você vem hoje à noite? Não sei ainda")
        check("nl", "Ik kom vanavond niet, misschien morgen")
        check("pl", "Cześć, gdzie jesteś? Będę później")
    }

    @Test
    fun englishForAGermanUser() {
        check("en", "Are you coming tonight?", "I'll be there in five minutes", "Thank you so much", expected = listOf("de"))
    }

    @Test
    fun otherScripts() {
        check("ru", "Привет, как дела?")
        check("uk", "Привіт, як справи?")
        check("el", "Καλημέρα, τι κάνεις;")
        check("ja", "今日は何をしていますか")
        check("zh", "你今天晚上来吗")
        check("ko", "오늘 저녁에 올 거야?")
    }

    @Test
    fun theUsersLanguagesNeedLessEvidence() {
        assertEquals("de", TextLanguage.detect("Danke!", listOf("en", "de")))
        assertEquals("de", TextLanguage.detect("Super Idee, morgen!", listOf("en", "de")))
    }

    @Test
    fun saysNothingWhenItCannotTell() {
        listOf("", "ok", "👍😂", "12:30?", "Anna", "https://example.com/der/die/das", "@der #und").forEach {
            assertNull(it, TextLanguage.detect(it, listOf("en")))
        }
        // A borrowed word doesn't turn an English sentence into another language.
        assertEquals("en", TextLanguage.detect("We had such a good time at the Oktoberfest, danke", listOf("en")))
    }

    @Test
    fun vietnameseIsNotTakenForAnotherLanguage() {
        assertEquals("vi", TextLanguage.detect("Mình về nhà rồi, có gì gọi nhé", listOf("vi")))
        assertEquals("vi", TextLanguage.detect("Hôm nay bạn có đi làm không?", listOf("en")))
        assertEquals("it", TextLanguage.detect("Ciao, guarda questo, è molto bello", listOf("vi")))
    }
}
