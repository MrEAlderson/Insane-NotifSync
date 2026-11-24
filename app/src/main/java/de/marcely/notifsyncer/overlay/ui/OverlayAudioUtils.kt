package de.marcely.notifsyncer.overlay.ui

import android.media.AudioFormat
import android.media.AudioTrack
import android.speech.tts.TextToSpeech
import java.util.Locale

enum class SoundType { BLINK, INVERTED_BLINK }

fun playSound(type: SoundType) {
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
            val valDouble = kotlin.math.sin(2 * Math.PI * freq * t) * envelope * 0.3
            val sample = (valDouble * 32767).toInt().toShort()
            generatedSnd[2 * i] = (sample.toInt() and 0x00ff).toByte()
            generatedSnd[2 * i + 1] = ((sample.toInt() and 0xff00) ushr 8).toByte()
        }

        val audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION)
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

fun replaceSpokenEmojis(text: String): String {
    var res = text
    val map = mapOf(
        "happy face" to "😊",
        "happy emoji" to "😊",
        "smiling face" to "😊",
        "smile" to "😊",
        "laughing" to "😂",
        "laugh" to "😂",
        "lol" to "😂",
        "rofl" to "😂",
        "heart" to "❤️",
        "love" to "❤️",
        "red heart" to "❤️",
        "thumbs up" to "👍",
        "thumbsup" to "👍",
        "good" to "👍",
        "thumbs down" to "👎",
        "sad face" to "😢",
        "sad emoji" to "😢",
        "sad" to "😢",
        "crying" to "😭",
        "fire" to "🔥",
        "lit" to "🔥",
        "wink" to "😉",
        "winking face" to "😉",
        "surprised" to "😮",
        "wow" to "😮",
        "thinking" to "🤔",
        "thinking face" to "🤔",
        "party" to "🎉",
        "celebration" to "🎉",
        "clap" to "👏",
        "applause" to "👏",
        "ok" to "👌",
        "okay" to "👌",
        "pray" to "🙏",
        "folded hands" to "🙏",
        "star" to "⭐",
        "cool" to "😎",
        "sunglasses" to "😎"
    )
    for ((phrase, emoji) in map) {
        val regex = Regex("\\b${Regex.escape(phrase)}\\b", RegexOption.IGNORE_CASE)
        res = res.replace(regex, emoji)
    }
    return res
}

fun isPhoneNumber(text: String): Boolean {
    val trimmed = text.trim()
    if (trimmed.length < 5) return false
    return Regex("^\\+?[0-9\\s\\-()]{5,25}$").matches(trimmed)
}

object OverlayVoiceTranslations {
    @Suppress("DEPRECATION")
    private fun getLang(tts: TextToSpeech?, speechLanguages: List<String>): String {
        val primaryLang = speechLanguages.firstOrNull()?.takeIf { it.isNotBlank() }
        val ttsLocale = tts?.voice?.locale ?: tts?.language
        val langTag = primaryLang ?: ttsLocale?.toLanguageTag() ?: Locale.getDefault().toLanguageTag()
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

    fun getYourMessageText(text: String, tts: TextToSpeech?, speechLanguages: List<String>): String {
        return when (getLang(tts, speechLanguages)) {
            "de" -> "Deine Nachricht: $text"
            "fr" -> "Votre message : $text"
            "es" -> "Tu mensaje: $text"
            else -> "Your message: $text"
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

    fun getOkSentText(tts: TextToSpeech?, speechLanguages: List<String>): String {
        return when (getLang(tts, speechLanguages)) {
            "de" -> "Gesendet"
            "fr" -> "Envoyé"
            "es" -> "Enviado"
            else -> "Sent"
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

    /** Read aloud for a message that is only a photo or a sticker. */
    fun getImageMessageText(isSticker: Boolean, tts: TextToSpeech?, speechLanguages: List<String>): String {
        return when (getLang(tts, speechLanguages)) {
            "de" -> if (isSticker) "ein Sticker" else "ein Foto"
            "fr" -> if (isSticker) "un sticker" else "une photo"
            "es" -> if (isSticker) "un sticker" else "una foto"
            else -> if (isSticker) "a sticker" else "a photo"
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
        "nein", "nee", "abbrechen", "nicht", "stopp",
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
        "ja", "jawohl", "genau", "senden", "schicken", "richtig", "klar",
        "oui", "ouais", "envoyer", "envoie", "d'accord", "dacc",
        "sí", "si", "claro", "enviar", "envía", "envia", "vale", "correcto"
    )

    /** Interprets a spoken answer to a yes/no question ("Send it?", "Do you want to reply?"). */
    fun classifyAnswer(spoken: String): Answer {
        val words = spoken.lowercase(Locale.ROOT)
            .split(Regex("[^\\p{L}']+"))
            .filter { it.isNotBlank() }
        if (words.isEmpty()) return Answer.UNKNOWN
        // "Don't send" contains "send", so the negative and the correction words win.
        if (words.any { it in noWords }) return Answer.NO
        if (words.any { it in retryWords }) return Answer.RETRY
        if (words.any { it in yesWords }) return Answer.YES
        return Answer.UNKNOWN
    }

    fun getNothingSentText(tts: TextToSpeech?, speechLanguages: List<String>): String {
        return when (getLang(tts, speechLanguages)) {
            "de" -> "Abgebrochen"
            "fr" -> "Annulé"
            "es" -> "Cancelado"
            else -> "Canceled"
        }
    }
}
