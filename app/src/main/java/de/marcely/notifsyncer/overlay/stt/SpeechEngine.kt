package de.marcely.notifsyncer.overlay.stt

/** What one listening turn is for. */
data class ListenRequest(
    /** A short yes / no / change answer (ends quickly) rather than a dictated message. */
    val yesNo: Boolean,
    /** Speech languages chosen in the settings (BCP-47 tags), most important first; may be empty. */
    val languages: List<String>,
    /** Words (or names) likely to be said, for recognizers that can be nudged. */
    val expectedWords: List<String> = emptyList(),
    /** Until when (uptime, ms) the microphone would hear the app's own start tone; 0 without one. */
    val toneEndsAt: Long = 0L,
    /** Tell the language with [LanguageId] (experimental; several languages, model downloaded). */
    val detectLanguage: Boolean = false,
    /** The language last understood; used with [detectLanguage]. */
    val memory: LanguageMemory? = null,
    /** For [yesNo]: whether a text is an answer. If not, other languages are tried. */
    val isAnswer: (String) -> Boolean = { true }
) {
    /**
     * How many windows at the start of a recording, whose microphone opened at [micOpenedAt]
     * (uptime, ms), are to be blanked because of the start tone: none if it opened after the tone.
     */
    fun deafWindows(micOpenedAt: Long, windowMs: Int): Int =
        ((toneEndsAt - micOpenedAt).coerceAtLeast(0L).toInt() + windowMs - 1) / windowMs
}

enum class SpeechError {
    /** Nothing (intelligible) was said. Worth asking again. */
    NOT_UNDERSTOOD,
    /** The recognizer lacks the language. */
    LANGUAGE_UNAVAILABLE,
    /** The app can't record right now (Android blocks the microphone in the background). */
    MIC_BLOCKED,
    /** Anything else. */
    FAILED
}

/** Callbacks of one listening turn. All of them arrive on the main thread. */
interface SpeechCallbacks {
    /** The microphone is open. */
    fun onListening()
    /** Input level 0..1, for the mic animation. */
    fun onLevel(level: Float)
    /** The user stopped speaking; the text is being worked out. */
    fun onSpeechEnded()
    /** Preliminary text while dictating. */
    fun onPartial(text: String)
    /** Final result: the recognizer's guesses, best first (never empty). */
    fun onResults(alternatives: List<String>)
    fun onError(error: SpeechError, detail: String? = null)
}

/**
 * A speech recognizer for one listening turn at a time. Calls come from the main thread; after
 * [stop] no callback of that turn arrives anymore.
 */
interface SpeechEngine {
    fun start(request: ListenRequest, callbacks: SpeechCallbacks)

    /** Stop listening now and deliver the result for what was said so far ("Done"). */
    fun finishNow()

    /** Abort the current turn; nothing is delivered. */
    fun stop()
}
