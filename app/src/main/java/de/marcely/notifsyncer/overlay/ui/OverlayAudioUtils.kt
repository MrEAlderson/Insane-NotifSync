package de.marcely.notifsyncer.overlay.ui

import android.media.AudioFormat
import android.media.AudioTrack
import android.speech.tts.TextToSpeech
import de.marcely.notifsyncer.overlay.SpeechBuilder
import de.marcely.notifsyncer.overlay.SpeechPlan
import de.marcely.notifsyncer.overlay.SpeechSegment
import java.util.Locale

enum class SoundType { BLINK, INVERTED_BLINK }

fun playSound(type: SoundType, force: Boolean = false) {
    val settings = runCatching { de.marcely.notifsyncer.MessengerApp.instance.settingsManager }.getOrNull()
    // force: the settings' test button plays it even while the tones are off.
    if (!force && settings?.overlaySoundEnabled == false) return
    val volume = (settings?.overlaySoundVolume ?: 1f).coerceIn(0f, 3f)
    val usage = settings?.overlaySoundChannel?.usage ?: android.media.AudioAttributes.USAGE_NOTIFICATION
    try {
        val sampleRate = 16000
        val numSamples = sampleRate / 5 // 200ms
        val generatedSnd = ByteArray(2 * numSamples)

        val freq1 = if (type == SoundType.BLINK) 880.0 else 1100.0
        val freq2 = if (type == SoundType.BLINK) 1760.0 else 550.0

        for (i in 0 until numSamples) {
            val t = i.toDouble() / sampleRate
            val freq = if (i < numSamples / 2) freq1 else freq2
            val envelope = kotlin.math.sin(Math.PI * i / numSamples)
            // 0.3 is the original loudness (volume 1.0); capped below clipping.
            val valDouble = kotlin.math.sin(2 * Math.PI * freq * t) * envelope * (0.3 * volume).coerceAtMost(0.95)
            val sample = (valDouble * 32767).toInt().toShort()
            generatedSnd[2 * i] = (sample.toInt() and 0x00ff).toByte()
            generatedSnd[2 * i + 1] = ((sample.toInt() and 0xff00) ushr 8).toByte()
        }

        val audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                android.media.AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(generatedSnd.size)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()

        try {
            audioTrack.write(generatedSnd, 0, generatedSnd.size)
            audioTrack.play()
        } catch (e: Exception) {
            // Otherwise the native AudioTrack leaks until finalization.
            try { audioTrack.release() } catch (_: Exception) {}
            throw e
        }
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            try {
                audioTrack.stop()
                audioTrack.release()
            } catch (_: Exception) {}
        }, 350)
    } catch (_: Exception) {}
}

/** Spoken emoji names next to "emoji" / "smiley" (any supported language) become emojis; see [SpokenEmojis]. */
fun replaceSpokenEmojis(text: String, languages: List<String> = emptyList()): String = SpokenEmojis.replace(text, languages)

fun isPhoneNumber(text: String): Boolean {
    val trimmed = text.trim()
    if (trimmed.length < 5) return false
    return Regex("^\\+?[0-9\\s\\-()]{5,25}$").matches(trimmed)
}

object OverlayVoiceTranslations {
    // Not the engine's current language: that changes with the text it is reading.
    private fun getLang(tts: TextToSpeech?, speechLanguages: List<String>): String {
        val langTag = speechLanguages.firstOrNull()?.takeIf { it.isNotBlank() } ?: Locale.getDefault().toLanguageTag()
        return Locale.forLanguageTag(langTag).language.lowercase(Locale.ROOT)
    }

    fun getSays(sender: String, tts: TextToSpeech?, speechLanguages: List<String>): String {
        return when (getLang(tts, speechLanguages)) {
            "de" -> "$sender schrieb"
            "fr" -> "$sender a dit"
            "es" -> "$sender dice"
            else -> "$sender says"
        }
    }

    fun getConfirmPrompt(displayName: String, text: String, tts: TextToSpeech?, speechLanguages: List<String>): String {
        val isPhone = isPhoneNumber(displayName)
        return when (getLang(tts, speechLanguages)) {
            "de" -> if (isPhone) "An die Person senden: $text?" else "An $displayName senden: $text?"
            "fr" -> if (isPhone) "Envoyer à la personne : $text ?" else "Envoyer à $displayName : $text ?"
            "es" -> if (isPhone) "¿Enviar a la persona: $text?" else "¿Enviar a $displayName: $text?"
            else -> if (isPhone) "Send to the person: $text?" else "Send to $displayName: $text?"
        }
    }

    /** [getConfirmPrompt] with the dictated message spoken in its own language. */
    fun getConfirmSpeech(displayName: String, text: String, plan: SpeechPlan, speechLanguages: List<String>): List<SpeechSegment> {
        val marker = "\u0000"
        val prompt = getConfirmPrompt(displayName, marker, null, speechLanguages)
        val language = plan.languageOf(text)
        val speech = SpeechBuilder()
        speech.add(prompt.substringBefore(marker).trimEnd(), plan.ownLanguage)
        speech.separate(" ")
        // The closing question mark belongs to the message.
        speech.add(text + prompt.substringAfter(marker), language)
        return speech.build()
    }

    fun getOkSentText(tts: TextToSpeech?, speechLanguages: List<String>): String {
        return when (getLang(tts, speechLanguages)) {
            "de" -> "Gesendet"
            "fr" -> "Envoyé"
            "es" -> "Enviado"
            else -> "Sent"
        }
    }

    fun getNotSentText(tts: TextToSpeech?, speechLanguages: List<String>): String {
        return when (getLang(tts, speechLanguages)) {
            "de" -> "Die Nachricht konnte nicht gesendet werden"
            "fr" -> "Le message n'a pas pu être envoyé"
            "es" -> "No se ha podido enviar el mensaje"
            else -> "The message couldn't be sent"
        }
    }

    fun getTryAgainText(tts: TextToSpeech?, speechLanguages: List<String>): String {
        return when (getLang(tts, speechLanguages)) {
            "de" -> "Nochmal"
            "fr" -> "Encore"
            "es" -> "Otra vez"
            else -> "Again"
        }
    }

    fun getReplyPrompt(tts: TextToSpeech?, speechLanguages: List<String>): String {
        return when (getLang(tts, speechLanguages)) {
            "de" -> "Möchtest du antworten?"
            "fr" -> "Voulez-vous répondre ?"
            "es" -> "¿Quieres responder?"
            else -> "Do you want to reply?"
        }
    }

    fun getDictatePrompt(tts: TextToSpeech?, speechLanguages: List<String>): String {
        return when (getLang(tts, speechLanguages)) {
            "de" -> "Was möchtest du sagen?"
            "fr" -> "Que voulez-vous dire ?"
            "es" -> "¿Qué quieres decir?"
            else -> "What's your message?"
        }
    }

    /**
     * Shown on a card in place of a photo or sticker that isn't displayed itself. Same language
     * choice as the read-aloud prompts (primary speech language, else the device's).
     */
    fun getImageLabel(isSticker: Boolean, tts: TextToSpeech?, speechLanguages: List<String>): String {
        return when (getLang(tts, speechLanguages)) {
            "de" -> if (isSticker) "Sticker" else "Foto"
            "fr" -> if (isSticker) "Sticker" else "Photo"
            "es" -> if (isSticker) "Sticker" else "Foto"
            else -> if (isSticker) "Sticker" else "Photo"
        }
    }

    fun getDidntCatchText(tts: TextToSpeech?, speechLanguages: List<String>): String {
        return when (getLang(tts, speechLanguages)) {
            "de" -> "Entschuldigung, das habe ich nicht verstanden"
            "fr" -> "Désolé, je n'ai pas compris"
            "es" -> "Perdona, no te he entendido"
            else -> "Sorry, I didn't catch that"
        }
    }

    enum class Answer { YES, NO, RETRY, UNKNOWN }

    /** Words the recognizer is nudged towards while waiting for a yes/no answer. */
    val answerWords: List<String> get() = (yesWords + noWords + retryWords).toList()

    private val noWords = setOf(
        "no", "nope", "cancel", "don't", "dont", "stop", "never",
        "nein", "nee", "nö", "abbrechen", "nicht", "stopp", "stornieren", "verwerfen",
        "non", "annuler", "pas", "arrête",
        "cancelar", "nada"
    )
    private val retryWords = setOf(
        "change", "again", "retry", "redo",
        "ändern", "nochmal", "wiederholen", "neu",
        "changer", "recommencer", "encore",
        "cambiar", "repetir", "otra"
    )
    private val yesWords = setOf(
        "yes", "yeah", "yep", "yup", "sure", "send", "ok", "okay", "correct", "right",
        "ja", "jap", "jup", "jawohl", "jawoll", "genau", "senden", "absenden", "schicken", "richtig", "klar", "passt",
        "oui", "ouais", "envoyer", "envoie", "d'accord", "dacc",
        "sí", "si", "claro", "enviar", "envía", "envia", "vale", "correcto"
    )

    /** Answers are short. Anything longer is talk in the car, or the radio. */
    private const val MAX_ANSWER_WORDS = 6

    /** Interprets a spoken answer to a yes/no question ("Send it?", "Do you want to reply?"). */
    fun classifyAnswer(spoken: String): Answer {
        val words = spoken.lowercase(Locale.ROOT)
            .split(Regex("[^\\p{L}']+"))
            .filter { it.isNotBlank() }
        if (words.isEmpty() || words.size > MAX_ANSWER_WORDS) return Answer.UNKNOWN
        // "No, change it" asks for a correction rather than to drop the message; neither sends.
        if (words.any { it in retryWords }) return Answer.RETRY
        // "Don't send" contains "send", so the negative words win over the positive ones.
        if (words.any { it in noWords }) return Answer.NO
        if (words.any { it in yesWords }) return Answer.YES
        return Answer.UNKNOWN
    }

    /**
     * The answer among a recognizer's guesses, best first: that of the first guess that is one. A
     * "yes" that another guess hears as "no" is not taken, as it would send the message.
     */
    fun classifyAnswers(alternatives: List<String>): Answer {
        val answers = alternatives.map(::classifyAnswer).filter { it != Answer.UNKNOWN }
        val first = answers.firstOrNull() ?: return Answer.UNKNOWN
        return if (first == Answer.YES && Answer.NO in answers) Answer.UNKNOWN else first
    }

    private val cancelCommands = setOf("abbrechen", "cancel", "annuler", "cancelar")

    /** The whole dictation is the word for giving up, not a message to send. */
    fun isCancelCommand(dictated: String): Boolean =
        dictated.lowercase(Locale.ROOT).trim { !it.isLetter() } in cancelCommands

    fun getNothingSentText(tts: TextToSpeech?, speechLanguages: List<String>): String {
        return when (getLang(tts, speechLanguages)) {
            "de" -> "Abgebrochen"
            "fr" -> "Annulé"
            "es" -> "Cancelado"
            else -> "Canceled"
        }
    }
}
