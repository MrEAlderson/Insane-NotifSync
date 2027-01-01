package de.marcely.notifsyncer.overlay

import de.marcely.notifsyncer.network.notification.NotificationImages
import de.marcely.notifsyncer.overlay.ui.OverlayVoiceTranslations

/** A message to read aloud. */
data class SpokenMessage(
    val sender: String,
    val text: String,
    val hasImage: Boolean = false,
    val imageMime: String? = null,
)

/**
 * Conversations as they are read aloud: what was shared is named ("Anna has shared a photo")
 * instead of reading out what the messenger wrote for it, links are named (see [SpokenLinks])
 * and an emoji repeated in a row is said once. Who writes is only named when it is someone else
 * than before. Each text is spoken in the language it is written in, our words around it in theirs
 * (see [SpeechPlan]).
 */
object SpokenMessages {

    enum class Media { PHOTO, STICKER, GIF, VIDEO, VOICE }

    /** [messages] in [language], one that [SpeechPlan] has phrases for. */
    fun speech(messages: List<SpokenMessage>, language: String): String =
        segments(messages, SpeechPlan(listOf(language), language, detect = false))
            .joinToString(" ") { it.text }

    /**
     * [messages] as [plan] speaks them. [history] holds earlier messages too: a text too short to
     * tell its language goes by what its sender wrote.
     */
    fun segments(
        messages: List<SpokenMessage>,
        plan: SpeechPlan,
        history: List<SpokenMessage> = messages,
    ): List<SpeechSegment> {
        val parts = mutableListOf<Part>()
        for (message in messages) {
            val part = partOf(message)
            val last = parts.lastOrNull()
            val sameKind = last != null && last.sender == part.sender && last.media == part.media
            // "2 photos" rather than the same sentence twice.
            if (sameKind && part.media != null && part.texts.isEmpty() && last!!.texts.isEmpty()) {
                last.count++
            } else {
                parts += part
            }
        }
        val written = history.filter { standInFor(it.text) == null }.groupBy({ it.sender }, { it.text })
        val speech = SpeechBuilder()
        var previousSender: String? = null
        for (part in parts) {
            speech.separate(". ")
            add(speech, part, plan, written[part.sender].orEmpty(), named = part.sender != previousSender)
            previousSender = part.sender
        }
        return speech.build()
    }

    /** Any other text as it is read aloud. */
    fun clean(text: String, language: String): String = collapseEmojis(SpokenLinks.shorten(text, language))

    /**
     * Adds someone's [text], read in [language]. Links in it are named in that language; without
     * words for it, they are named in ours, with its voice.
     */
    fun addText(speech: SpeechBuilder, text: String, language: String?, plan: SpeechPlan) {
        val within = plan.phraseLanguageWithin(language)
        if (within != null) {
            speech.add(clean(text, within), language)
            return
        }
        for ((piece, isLink) in SpokenLinks.split(text, plan.phraseLanguage)) {
            val spoken = collapseEmojis(piece).trim()
            if (spoken.isEmpty()) continue
            speech.add(spoken, if (isLink) plan.ownLanguage else language)
            speech.separate(" ")
        }
    }

    private class Part(val sender: String, val media: Media?, val texts: List<String>, var count: Int = 1)

    private fun partOf(message: SpokenMessage): Part {
        val standIn = standInFor(message.text)
        val media = when {
            !message.hasImage -> standIn
            // The picture of a video is only its preview.
            standIn == Media.VIDEO || message.text.trimStart().startsWith("🎥") -> Media.VIDEO
            standIn == Media.GIF || message.imageMime == "image/gif" -> Media.GIF
            NotificationImages.isStickerMime(message.imageMime) -> Media.STICKER
            else -> Media.PHOTO
        }
        val text = when {
            media == null -> message.text
            standIn != null || !message.hasImage -> ""
            else -> imageCaptionOf(message.text)
        }
        return Part(message.sender, media, if (media != null && text.isBlank()) emptyList() else listOf(text))
    }

    /** Without [named], the sender was the one before too and isn't named again. */
    private fun add(speech: SpeechBuilder, part: Part, plan: SpeechPlan, context: List<String>, named: Boolean) {
        val language = plan.phraseLanguage
        val media = part.media
        val intro = when {
            media == null -> if (named) OverlayVoiceTranslations.getSays(part.sender, null, listOf(language)) else null
            named -> shared(part.sender, amount(media, part.count, language), language)
            else -> alsoShared(amount(media, part.count, language), language)
        }
        if (media != null && part.texts.isEmpty()) {
            speech.add(intro.orEmpty(), plan.ownLanguage)
            return
        }
        if (intro != null) {
            speech.add("$intro:", plan.ownLanguage)
            speech.separate(" ")
        }
        for (text in part.texts) {
            addText(speech, text, plan.languageOf(text, context), plan)
            speech.separate(". ")
        }
    }

    private fun shared(sender: String, what: String, language: String) = when (language) {
        "de" -> "$sender hat $what geteilt"
        "fr" -> "$sender a partagé $what"
        "es" -> "$sender ha compartido $what"
        "it" -> "$sender ha condiviso $what"
        "ru" -> "$sender присылает $what"
        "uk" -> "$sender надсилає $what"
        "pl" -> "$sender wysyła $what"
        "tr" -> "$sender $what paylaştı"
        "ko" -> "$sender 님이 $what 보냈습니다"
        "vi" -> "$sender đã chia sẻ $what"
        else -> "$sender has shared $what"
    }

    private fun alsoShared(what: String, language: String) = when (language) {
        "de" -> "Und $what"
        "fr" -> "Et $what"
        "es" -> "Y $what"
        "it" -> "E $what"
        "ru" -> "И $what"
        "uk" -> "І $what"
        "pl" -> "I $what"
        "tr" -> "Ve $what"
        "ko" -> "그리고 $what"
        "vi" -> "Và $what"
        else -> "And $what"
    }

    private fun amount(media: Media, count: Int, language: String): String {
        // One and several, per language.
        val (one, many) = when (language) {
            "de" -> when (media) {
                Media.PHOTO -> "ein Foto" to "Fotos"
                Media.STICKER -> "einen Sticker" to "Sticker"
                Media.GIF -> "ein GIF" to "GIFs"
                Media.VIDEO -> "ein Video" to "Videos"
                Media.VOICE -> "eine Sprachnachricht" to "Sprachnachrichten"
            }
            "fr" -> when (media) {
                Media.PHOTO -> "une photo" to "photos"
                Media.STICKER -> "un sticker" to "stickers"
                Media.GIF -> "un GIF" to "GIF"
                Media.VIDEO -> "une vidéo" to "vidéos"
                Media.VOICE -> "un message vocal" to "messages vocaux"
            }
            "es" -> when (media) {
                Media.PHOTO -> "una foto" to "fotos"
                Media.STICKER -> "un sticker" to "stickers"
                Media.GIF -> "un GIF" to "GIFs"
                Media.VIDEO -> "un vídeo" to "vídeos"
                Media.VOICE -> "un mensaje de voz" to "mensajes de voz"
            }
            "it" -> when (media) {
                Media.PHOTO -> "una foto" to "foto"
                Media.STICKER -> "uno sticker" to "sticker"
                Media.GIF -> "una GIF" to "GIF"
                Media.VIDEO -> "un video" to "video"
                Media.VOICE -> "un messaggio vocale" to "messaggi vocali"
            }
            "ru" -> when (media) {
                Media.PHOTO -> "фото" to "фото"
                Media.STICKER -> "стикер" to slavic(count, "стикер", "стикера", "стикеров")
                Media.GIF -> "гифку" to "GIF"
                Media.VIDEO -> "видео" to "видео"
                Media.VOICE -> "голосовое сообщение" to slavic(count, "голосовое сообщение", "голосовых сообщения", "голосовых сообщений")
            }
            "uk" -> when (media) {
                Media.PHOTO -> "фото" to "фото"
                Media.STICKER -> "стікер" to slavic(count, "стікер", "стікери", "стікерів")
                Media.GIF -> "гіфку" to "GIF"
                Media.VIDEO -> "відео" to "відео"
                Media.VOICE -> "голосове повідомлення" to slavic(count, "голосове повідомлення", "голосові повідомлення", "голосових повідомлень")
            }
            "pl" -> when (media) {
                Media.PHOTO -> "zdjęcie" to slavic(count, "zdjęć", "zdjęcia", "zdjęć")
                Media.STICKER -> "naklejkę" to slavic(count, "naklejek", "naklejki", "naklejek")
                Media.GIF -> "GIF-a" to slavic(count, "GIF-ów", "GIF-y", "GIF-ów")
                Media.VIDEO -> "film" to slavic(count, "filmów", "filmy", "filmów")
                Media.VOICE -> "wiadomość głosową" to slavic(count, "wiadomości głosowych", "wiadomości głosowe", "wiadomości głosowych")
            }
            "tr" -> when (media) {
                Media.PHOTO -> "bir fotoğraf" to "fotoğraf"
                Media.STICKER -> "bir çıkartma" to "çıkartma"
                Media.GIF -> "bir GIF" to "GIF"
                Media.VIDEO -> "bir video" to "video"
                Media.VOICE -> "bir sesli mesaj" to "sesli mesaj"
            }
            "ko" -> when (media) {
                Media.PHOTO -> "사진" to "사진 #장"
                Media.STICKER -> "스티커" to "스티커 #개"
                Media.GIF -> "GIF" to "GIF #개"
                Media.VIDEO -> "동영상" to "동영상 #개"
                Media.VOICE -> "음성 메시지" to "음성 메시지 #개"
            }
            "vi" -> when (media) {
                Media.PHOTO -> "một ảnh" to "ảnh"
                Media.STICKER -> "một nhãn dán" to "nhãn dán"
                Media.GIF -> "một ảnh GIF" to "ảnh GIF"
                Media.VIDEO -> "một video" to "video"
                Media.VOICE -> "một tin nhắn thoại" to "tin nhắn thoại"
            }
            else -> when (media) {
                Media.PHOTO -> "a photo" to "photos"
                Media.STICKER -> "a sticker" to "stickers"
                Media.GIF -> "a GIF" to "GIFs"
                Media.VIDEO -> "a video" to "videos"
                Media.VOICE -> "a voice message" to "voice messages"
            }
        }
        return when {
            count == 1 -> one
            // Where the number doesn't come first.
            '#' in many -> many.replace("#", "$count")
            else -> "$count $many"
        }
    }

    /** The form that goes with [count]: 21, 2 to 4 (but not 12 to 14), or any other number. */
    private fun slavic(count: Int, one: String, few: String, many: String): String = when {
        count % 100 in 11..14 -> many
        count % 10 == 1 -> one
        count % 10 in 2..4 -> few
        else -> many
    }

    // ---- What messengers write instead of media --------------------------------------------------

    private val standIns: Map<String, Media> = buildMap {
        fun add(media: Media, vararg texts: String) = texts.forEach { put(bareText(it), media) }
        add(
            Media.PHOTO,
            "photo", "a photo", "sent a photo", "sent an image", "image", "picture",
            "foto", "ein foto", "hat ein foto gesendet", "foto gesendet", "bild",
            "photo envoyée", "a envoyé une photo", "imagen", "foto enviada", "envió una foto",
            "immagine", "фото", "фотография", "изображение", "фотографія", "зображення", "zdjęcie", "obraz",
            "fotoğraf", "resim", "사진", "이미지", "ảnh", "hình ảnh",
        )
        add(
            Media.STICKER,
            "sticker", "sent a sticker", "sticker gesendet", "hat einen sticker gesendet",
            "autocollant", "envió un sticker",
            "adesivo", "стикер", "стікер", "наліпка", "naklejka", "çıkartma", "스티커", "nhãn dán",
        )
        add(Media.GIF, "gif", "sent a gif", "gif gesendet", "hat ein gif gesendet", "гифка", "гіфка")
        add(
            Media.VIDEO,
            "video", "a video", "sent a video", "ein video", "video gesendet", "hat ein video gesendet",
            "vidéo", "a envoyé une vidéo", "video enviado", "envió un video",
            "видео", "відео", "wideo", "film", "동영상", "비디오",
        )
        add(
            Media.VOICE,
            "voice message", "sent a voice message", "audio", "sprachnachricht", "sprachnachricht gesendet",
            "hat eine sprachnachricht gesendet", "message vocal", "mensaje de voz", "nota de voz",
            "messaggio vocale", "голосовое сообщение", "голосове повідомлення", "wiadomość głosowa", "sesli mesaj",
            "аудио", "аудіо", "음성 메시지", "tin nhắn thoại",
        )
    }

    private val DURATION = Regex("""\(?\b\d{1,2}(?::\d{2}){1,2}\b\)?""")

    /** The media [text] only stands for ("📷 Photo", "🎤 Voice message (0:12)"); null for real text. */
    private fun standInFor(text: String): Media? {
        val written = text.replace(DURATION, "").trim()
        val bare = bareText(written)
        if (bare.isNotEmpty()) return standIns[bare]
        // Nothing but the symbol of it.
        return when (written.removeSuffix("️")) {
            "📷", "📸" -> Media.PHOTO
            "🎥" -> Media.VIDEO
            "🎤" -> Media.VOICE
            else -> null
        }
    }

    // ---- Emojis ----------------------------------------------------------------------------------

    private const val SYMBOL = """[\x{1F000}-\x{1F1E5}\x{1F200}-\x{1F3FA}\x{1F400}-\x{1FAFF}\x{2300}-\x{23FF}\x{2600}-\x{27BF}\x{2B00}-\x{2BFF}]"""
    private const val MODIFIERS = """[\x{FE0F}\x{1F3FB}-\x{1F3FF}\x{E0020}-\x{E007F}]*"""

    /** One emoji as it is seen: a flag, or a symbol with its tone and whatever is joined to it. */
    private val EMOJI = Regex("""[\x{1F1E6}-\x{1F1FF}]{2}|$SYMBOL$MODIFIERS(?:\x{200D}$SYMBOL$MODIFIERS)*""")

    private fun collapseEmojis(text: String): String {
        val result = StringBuilder()
        var copied = 0
        var previous: MatchResult? = null
        for (emoji in EMOJI.findAll(text)) {
            val before = previous
            val repeated = before != null && before.value == emoji.value &&
                text.substring(before.range.last + 1, emoji.range.first).isBlank()
            // A repeat is left out, along with the space before it.
            if (!repeated) result.append(text, copied, emoji.range.last + 1)
            copied = emoji.range.last + 1
            previous = emoji
        }
        return result.append(text, copied, text.length).toString()
    }
}
