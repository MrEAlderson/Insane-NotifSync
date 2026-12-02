package de.marcely.notifsyncer.overlay.stt

/** The language last understood, kept across restarts. */
interface LanguageMemory {
    /** ISO 639-1, or "". */
    var lastHeard: String
}

/** How far the language detector is believed, depending on how much voice it had. */
object LanguageRules {
    /** Under this much voice (a word) the detector doesn't overrule what is expected. */
    const val TRUST_MS = 1_000
    private const val SHORT_MS = 2_000
    const val LONG_MS = 3_500

    /** While speaking, the recognizer starts over in another language only if the detector is this sure. */
    const val EARLY_SWITCH = 0.9f
    /** The same, where text is already on the screen (in the wrong language). */
    const val EARLY_SWITCH_HARD = 0.97f
    /** After speaking, where the recognizer doesn't say how sure it is. */
    const val FINAL_SWITCH_UNKNOWN = 0.88f
    /** After speaking, where the recognizer is unsure of its text. */
    const val FINAL_SWITCH = 0.75f

    /** [base], raised for a short stretch of voice, on which the detector is least reliable. */
    fun needed(base: Float, voiceMs: Int): Float {
        val short = when {
            voiceMs < SHORT_MS -> 0.5f
            voiceMs < LONG_MS -> 0.25f
            else -> 0f
        }
        return base + (1f - base) * short
    }

    /** The language the recognizer is told, given the detector's [odds] and the one [expected]. */
    fun choose(odds: Map<String, Float>, expected: String, voiceMs: Int): String {
        val best = odds.maxByOrNull { it.value } ?: return expected
        return when {
            voiceMs < TRUST_MS -> expected
            voiceMs >= LONG_MS -> best.key
            best.value >= needed(FINAL_SWITCH_UNKNOWN, voiceMs) -> best.key
            else -> expected
        }
    }
}
