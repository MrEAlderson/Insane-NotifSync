package de.marcely.notifsyncer.overlay.stt

import kotlin.math.abs

/** Clean-up around the on-device models: the audio going in and the text coming out. */
object SpeechText {

    /**
     * Brings quiet recordings (weak headunit microphones) to a normal level. The level is taken
     * from the loud parts without the loudest half percent, so that one door slam or bump doesn't
     * keep the voice quiet. The gain is capped so pure noise isn't blown up. [padding] samples of
     * silence are put on both ends: a word that starts at the very first sample loses its onset.
     */
    fun prepareAudio(audio: FloatArray, padding: Int): FloatArray {
        val bins = IntArray(1001)
        for (v in audio) bins[(abs(v) * 1000).toInt().coerceIn(0, 1000)]++
        var above = audio.size / 200
        var bin = 1000
        while (bin > 0 && above >= bins[bin]) {
            above -= bins[bin]
            bin--
        }
        val loud = (bin + 1) / 1000f
        val gain = (0.6f / loud).coerceIn(1f, 8f)
        val out = FloatArray(audio.size + 2 * padding)
        for (i in audio.indices) out[padding + i] = (audio[i] * gain).coerceIn(-1f, 1f)
        return out
    }

    /** Phrases Whisper invents for silence or noise (learned from subtitles). */
    private val hallucinations = listOf(
        "untertitel im auftrag", "untertitel der amara", "untertitel von", "untertitelung", "amara.org",
        "copyright wdr", "thank you for watching", "thanks for watching", "subtitles by",
        "vielen dank für's zuschauen", "vielen dank fürs zuschauen", "sous-titres réalisés",
        "sottotitoli creati", "please subscribe"
    )

    /** Repeated this often, back to back, a phrase is a model stuck in a loop. */
    private const val LOOP_REPEATS = 5
    private const val MAX_LOOP_WORDS = 6

    /** The model's text without noise tags, invented phrases and loops; "" if nothing is left. */
    fun cleanUp(raw: String): String {
        // Bracketed tags such as [BLANK_AUDIO], (music), *Musik*, and stray note symbols.
        var text = raw.replace(Regex("\\[[^\\]]*]|\\([^)]*\\)|\\*[^*]*\\*|[♪♫]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        val lower = text.lowercase()
        // Only when that's (nearly) all of it, so a real message mentioning it survives.
        if (hallucinations.any { lower.contains(it) && lower.length < it.length + 25 }) return ""
        text = removeLoops(text)
        if (text.none { it.isLetterOrDigit() }) return ""
        return text
    }

    /**
     * "ja ja ja ja ja ja": noise makes the models repeat themselves. If that is all there is,
     * nothing was said (above all, it must not pass for a "yes"); within a longer text, one is
     * kept.
     */
    private fun removeLoops(text: String): String {
        val words = text.split(' ').filter { it.isNotEmpty() }
        val keys = words.map { w -> w.lowercase().filter { it.isLetterOrDigit() } }
        val kept = ArrayList<String>(words.size)
        var i = 0
        var looped = false
        while (i < words.size) {
            var skipped = false
            for (n in 1..MAX_LOOP_WORDS) {
                var repeats = 1
                while (i + (repeats + 1) * n <= words.size &&
                    (0 until n).all { keys[i + it] == keys[i + repeats * n + it] }
                ) repeats++
                if (repeats >= LOOP_REPEATS) {
                    if (i == 0 && repeats * n == words.size) return ""
                    kept += words.subList(i, i + n)
                    i += repeats * n
                    looped = true
                    skipped = true
                    break
                }
            }
            if (!skipped) kept += words[i++]
        }
        return if (looped) kept.joinToString(" ") else text
    }

    private val cyrillicLanguages = setOf("ru", "uk", "bg", "sr", "mk", "be", "kk", "mn", "tg")

    /**
     * True if [text] is mostly in Cyrillic or Greek letters although none of [languages] (ISO
     * 639-1) is written that way: a model that detects the language itself guessed wrong, as it
     * does on a few noisy words.
     */
    fun isForeignScript(text: String, languages: List<String>): Boolean {
        if (languages.isEmpty()) return false
        var letters = 0
        var cyrillic = 0
        var greek = 0
        for (c in text) {
            if (!c.isLetter()) continue
            letters++
            when (Character.UnicodeBlock.of(c)) {
                Character.UnicodeBlock.CYRILLIC -> cyrillic++
                Character.UnicodeBlock.GREEK -> greek++
                else -> {}
            }
        }
        if (letters == 0) return false
        if (cyrillic * 2 > letters) return languages.none { it in cyrillicLanguages }
        if (greek * 2 > letters) return "el" !in languages
        return false
    }
}
