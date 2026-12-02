package de.marcely.notifsyncer.overlay.stt

/**
 * Decides, from the voice detector's speech probability of each audio window, when somebody
 * started and stopped talking. All times are counted in windows.
 *
 * - The voice begins at [Config.startThreshold] and lasts while above the lower
 *   [Config.stayThreshold], so a weak syllable in road noise doesn't end it.
 * - It only counts once [Config.minVoiced] windows of it were heard: a bump or an indicator click
 *   followed by silence is forgotten, and listening goes on.
 * - During a pause the text so far can already be worked out ([Event.Speculate]); if the pause
 *   turns out to be the end, the result is there that much sooner.
 * - Long dictation is cut into pieces at pauses ([Event.Segment]): Whisper reads no more than 30
 *   seconds at once, and the wait after speaking only covers the last piece.
 */
class Endpointer(private val config: Config) {
    data class Config(
        val noSpeechTimeout: Int,
        val endSilence: Int,
        val speculateAfter: Int,
        val maxSpeech: Int,
        val preRoll: Int,
        val tailPad: Int,
        /** Pieces are cut at a pause once this long; [Int.MAX_VALUE] never. */
        val segmentAfter: Int,
        /** A piece is never longer than this, pause or not. */
        val segmentMax: Int,
        val minVoiced: Int = 5,
        /** Silence after which too little voice to count is forgotten. */
        val blipSilence: Int = 16,
        val startThreshold: Float = 0.5f,
        val stayThreshold: Float = 0.35f
    )

    /** Ranges are [from, to) in windows. */
    sealed interface Event {
        data object None : Event
        /** A pause: the audio of [from]..[to] is the final piece if nothing more is said. */
        data class Speculate(val from: Int, val to: Int) : Event
        /** A finished piece of a long dictation. */
        data class Segment(val from: Int, val to: Int) : Event
        /** Speaking is over. */
        data object SpeechEnded : Event
        /** Nobody said anything. */
        data object NoSpeech : Event
    }

    /** Windows seen so far. */
    var windows = 0
        private set
    /** Where the voice began; -1 before. */
    var speechStart = -1
        private set
    /** Behind the last window with voice. */
    var speechEnd = -1
        private set
    private var segmentStart = 0
    private var voiced = 0
    private var inVoice = false
    private var lastDip = -1

    /** Enough voice was heard to take it for speech. */
    val confirmed: Boolean get() = voiced >= config.minVoiced

    /** Windows with voice since the voice began. */
    val voicedWindows: Int get() = voiced

    /** The piece not yet handed out as a [Event.Segment]; null if there's no speech in it. */
    fun tail(): IntRange? {
        if (speechStart < 0 || speechEnd <= segmentStart) return null
        return segmentStart until (speechEnd + config.tailPad).coerceAtMost(windows)
    }

    /** The voice is heard right now (not in a pause). */
    val speaking: Boolean get() = inVoice

    fun feed(probability: Float): Event {
        val index = windows++
        inVoice = probability >= if (inVoice) config.stayThreshold else config.startThreshold
        if (inVoice) {
            if (speechStart < 0) {
                speechStart = index
                segmentStart = (index - config.preRoll).coerceAtLeast(0)
            }
            speechEnd = windows
            voiced++
        } else {
            lastDip = index
        }

        if (speechStart < 0) {
            return if (windows >= config.noSpeechTimeout) Event.NoSpeech else Event.None
        }
        val silent = windows - speechEnd
        if (!confirmed) {
            if (silent >= config.blipSilence) {
                speechStart = -1
                speechEnd = -1
                voiced = 0
            }
            return Event.None
        }
        if (silent >= config.endSilence || windows - speechStart >= config.maxSpeech) return Event.SpeechEnded

        if (silent == config.speculateAfter) {
            val piece = tail() ?: return Event.None
            if (speechEnd - segmentStart >= config.segmentAfter) {
                segmentStart = piece.last + 1
                return Event.Segment(piece.first, piece.last + 1)
            }
            return Event.Speculate(piece.first, piece.last + 1)
        }
        if (windows - segmentStart >= config.segmentMax) {
            // Cut at the latest dip in the voice, so as not to split a word, if there is a recent one.
            val cut = if (lastDip > segmentStart + config.segmentMax / 2) lastDip + 1 else windows
            val from = segmentStart
            segmentStart = cut
            return Event.Segment(from, cut)
        }
        return Event.None
    }
}
