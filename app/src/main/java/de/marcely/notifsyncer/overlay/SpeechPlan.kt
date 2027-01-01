package de.marcely.notifsyncer.overlay

import java.util.Locale

/**
 * A stretch of speech in one language. [language] is a base language ("de"), or null for the one
 * everything is read in unless told otherwise (the primary speech language, else the device's).
 */
data class SpeechSegment(val text: String, val language: String? = null)

/**
 * Which language each part of what is read aloud is spoken in: other people's text in the language
 * it is written in, our own words ("Anna says") in the language they are in.
 *
 * With [detect] off, everything is read in the primary language, as one piece.
 */
class SpeechPlan(speechLanguages: List<String>, deviceTag: String, private val detect: Boolean) {

    private val chosen = speechLanguages.filter { it.isNotBlank() }
    private val primary = baseOf(chosen.firstOrNull() ?: deviceTag)

    /** The languages the user is likely to be written in. */
    private val expected = (chosen + deviceTag).map(::baseOf).distinct()

    /** The language our own words are written in: the primary one if there are words for it. */
    val phraseLanguage: String = if (primary in PHRASE_LANGUAGES) primary else "en"

    /** For a segment of our own words. English ones standing in for e.g. Dutch are read as English. */
    val ownLanguage: String? = if (detect) segmentLanguage(phraseLanguage) else null

    /**
     * The language to read someone's [text] in. A text too short to tell ("ok 👍") goes by
     * [context], other texts of the same person, unless something in it says otherwise.
     */
    fun languageOf(text: String, context: List<String> = emptyList()): String? {
        if (!detect) return null
        val found = TextLanguage.detect(text, expected)
            ?: context.takeIf { it.isNotEmpty() }
                ?.let { TextLanguage.detect(it.joinToString("\n"), expected) }
                ?.takeIf { TextLanguage.allows(text, it) }
        return found?.let(::segmentLanguage)
    }

    /** The phrase language for words put into a text read in [language]: its own if there is one. */
    fun phraseLanguageWithin(language: String?): String? = when {
        language == null -> phraseLanguage.takeIf { it == primary }
        language in PHRASE_LANGUAGES -> language
        else -> null
    }

    private fun segmentLanguage(language: String): String? = language.takeIf { it != primary }

    companion object {
        private val PHRASE_LANGUAGES = setOf("en", "de", "fr", "es", "it", "ru", "uk", "pl", "tr", "ko", "vi")

        fun baseOf(tag: String): String = tag.substringBefore('-').substringBefore('_').lowercase(Locale.ROOT)
    }
}

/** Puts segments together; neighbours in the same language become one. */
class SpeechBuilder {
    private val segments = mutableListOf<SpeechSegment>()
    private var separator = ""

    /** Adds [text] in [language], after the separator asked for before it. */
    fun add(text: String, language: String?) {
        if (text.isEmpty()) return
        val last = segments.lastOrNull()
        when {
            last == null -> segments += SpeechSegment(text, language)
            last.language == language -> segments[segments.lastIndex] = SpeechSegment(last.text + separator + text, language)
            else -> {
                // The punctuation ends what came before.
                segments[segments.lastIndex] = SpeechSegment(last.text + separator.trimEnd(), last.language)
                segments += SpeechSegment(text, language)
            }
        }
        separator = ""
    }

    fun separate(with: String) {
        separator = with
    }

    fun build(): List<SpeechSegment> = segments.toList()
}
