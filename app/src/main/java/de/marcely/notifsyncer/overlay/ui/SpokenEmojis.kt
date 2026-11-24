package de.marcely.notifsyncer.overlay.ui

import java.text.Normalizer
import java.util.Locale

/**
 * Turns spoken emoji names in dictated text into emojis: "happy emoji" → 😊, "Daumen hoch Emoji"
 * → 👍, "emoji de corazón" → ❤️.
 *
 * Only a name next to a trigger word ("emoji", "smiley", "Emoji", "émoji", "эмодзи", ...) is
 * converted, so ordinary words ("I love you", "good morning") stay text. Names are matched
 * loosely, because speech recognition often gets the word slightly wrong or inflected: "glücker
 * emoji", "glücklicher Emoji" and "lachendes Smiley" all work. All languages of the speech
 * language list are covered at once, whatever is selected.
 */
object SpokenEmojis {

    /** Words that mark the name next to them as an emoji (normalized: lower case, no accents). */
    private val triggers = setOf(
        "emoji", "emojis", "emoticon", "emoticons", "smiley", "smileys", "smilie", "smilies", "smily",
        "emotikon", "emotikons", "emoticone", "emoticones", "emoticono", "emoticonos", "faccina", "faccine",
        "emotka", "emotki", "emoji's", "emodzi", "эмодзи", "смайлик", "смайл", "смайлика", "емодзі", "смайлику",
        "ifade"
    )

    /** Words that may sit between a trigger and the name after it ("emoji de corazón", "emoji with a heart"). */
    private val fillers = setOf(
        "de", "del", "di", "da", "du", "des", "con", "with", "of", "mit", "a", "an", "the", "un", "una", "uno",
        "le", "la", "el", "il", "lo", "o", "um", "uma", "een", "ein", "eine", "einen", "einem", "einer", "z", "с", "з"
    )

    /** Emoji → its names in the supported languages (several words = a phrase). */
    private val names: Map<String, List<String>> = mapOf(
        "😊" to listOf(
            "happy", "smile", "smiling", "smiley face", "happy face", "glad",
            "glücklich", "glück", "fröhlich", "froh", "lächeln", "lächelnd", "freude",
            "heureux", "heureuse", "content", "sourire", "souriant",
            "feliz", "sonrisa", "sonriente", "contento", "alegre",
            "felice", "sorriso", "sorridente", "contento",
            "sorridente", "alegre",
            "blij", "vrolijk", "glimlach",
            "szczęśliwy", "uśmiech", "wesoły",
            "счастливый", "улыбка", "радостный", "улыбающийся",
            "щасливий", "усмішка", "радісний",
            "mutlu", "gülümseme", "neşeli"
        ),
        "😂" to listOf(
            "laughing", "laugh", "lol", "tears of joy", "crying laughing", "funny",
            "lachen", "lachend", "lach", "lustig", "tränen lachen",
            "rire", "mdr", "larmes de joie", "drôle",
            "risa", "riendo", "carcajada", "gracioso",
            "ridere", "risata", "divertente",
            "rindo", "risada", "engraçado",
            "lachend", "grappig",
            "śmiech", "śmieszny",
            "смех", "смеющийся", "смешно",
            "сміх", "смішно",
            "gülme", "kahkaha", "komik"
        ),
        "❤️" to listOf(
            "heart", "red heart", "love",
            "herz", "herzchen", "liebe",
            "cœur", "coeur", "amour",
            "corazón", "amor",
            "cuore", "amore",
            "coração",
            "hart", "hartje", "liefde",
            "serce", "serduszko", "miłość",
            "сердце", "сердечко", "любовь",
            "серце", "серденько", "кохання",
            "kalp", "aşk"
        ),
        "👍" to listOf(
            "thumbs up", "thumb up", "thumbs", "like",
            "daumen hoch", "daumen", "like",
            "pouce", "pouce levé", "pouce en l'air",
            "pulgar arriba", "pulgar", "me gusta",
            "pollice su", "pollice", "pollice in su",
            "joinha", "polegar", "polegar para cima",
            "duim omhoog", "duim", "duimpje",
            "kciuk w górę", "kciuk",
            "палец вверх", "лайк", "класс",
            "палець вгору", "лайк",
            "başparmak", "beğen"
        ),
        "👎" to listOf(
            "thumbs down", "thumb down", "dislike",
            "daumen runter", "daumen nach unten",
            "pouce baissé", "pouce vers le bas",
            "pulgar abajo", "pulgar hacia abajo",
            "pollice giù", "pollice verso",
            "polegar para baixo",
            "duim omlaag", "duim naar beneden",
            "kciuk w dół",
            "палец вниз", "дизлайк",
            "палець вниз",
            "başparmak aşağı"
        ),
        "😢" to listOf(
            "sad", "sad face", "unhappy",
            "traurig", "trauer",
            "triste",
            "verdrietig",
            "smutny", "smutek",
            "грустный", "грусть", "печальный",
            "сумний", "сум",
            "üzgün", "hüzünlü"
        ),
        "😭" to listOf(
            "crying", "cry", "sobbing", "tears",
            "weinen", "weinend", "heulen", "tränen",
            "pleurer", "pleure", "larmes",
            "llorando", "llorar", "lágrimas",
            "piangere", "piangendo", "lacrime",
            "chorando", "chorar", "lágrimas",
            "huilen", "huilend", "tranen",
            "płacz", "płacze",
            "плач", "плачущий", "слёзы",
            "плач", "сльози",
            "ağlama", "ağlayan"
        ),
        "🔥" to listOf("fire", "lit", "feuer", "feu", "fuego", "fuoco", "fogo", "vuur", "ogień", "огонь", "вогонь", "ateş"),
        "😉" to listOf(
            "wink", "winking", "zwinkern", "zwinkernd", "zwinker", "clin d'oeil", "clin d'œil", "guiño", "guiñando",
            "occhiolino", "piscadela", "piscando", "knipoog", "knipogen", "mrugnięcie", "oczko",
            "подмигивающий", "подмигивание", "підморгування", "göz kırpma"
        ),
        "😮" to listOf(
            "surprised", "wow", "shocked", "astonished", "überrascht", "erstaunt", "staunend", "surpris", "étonné",
            "sorprendido", "asombrado", "sorpreso", "stupito", "surpreso", "verrast", "zaskoczony",
            "удивлённый", "удивленный", "удивление", "здивований", "şaşkın", "şaşırmış"
        ),
        "🤔" to listOf(
            "thinking", "think", "hmm", "nachdenklich", "denken", "denkend", "überlegen", "réfléchir", "pensif",
            "pensando", "pensativo", "pensieroso", "pensare", "denkend", "nadenken", "myślący", "myśleć",
            "задумчивый", "думаю", "задумливий", "düşünen", "düşünceli"
        ),
        "🎉" to listOf(
            "party", "celebration", "celebrate", "tada", "confetti", "feier", "feiern", "konfetti", "fête", "fêter",
            "fiesta", "celebración", "festa", "celebrazione", "comemoração", "feest", "feestje", "impreza",
            "праздник", "вечеринка", "свято", "parti", "kutlama"
        ),
        "👏" to listOf(
            "clap", "clapping", "applause", "klatschen", "applaus", "beifall", "applaudir", "applaudissements",
            "aplausos", "aplaudir", "applauso", "applausi", "palmas", "klappen", "brawa", "oklaski",
            "аплодисменты", "хлопать", "оплески", "alkış"
        ),
        "👌" to listOf("ok", "okay", "ok hand", "d'accord", "vale", "oké", "окей", "tamam"),
        "🙏" to listOf(
            "pray", "praying", "folded hands", "thanks", "thank you", "please", "beten", "danke", "bitte",
            "prière", "merci", "rezar", "gracias", "pregare", "grazie", "obrigado", "obrigada", "bidden", "bedankt",
            "modlitwa", "dziękuję", "молитва", "спасибо", "дякую", "dua", "teşekkür", "teşekkürler"
        ),
        "⭐" to listOf("star", "stern", "étoile", "estrella", "stella", "estrela", "ster", "gwiazda", "gwiazdka", "звезда", "зірка", "yıldız"),
        "😎" to listOf(
            "cool", "sunglasses", "sonnenbrille", "lässig", "lunettes de soleil", "gafas de sol", "genial",
            "occhiali da sole", "figo", "óculos de sol", "legal", "zonnebril", "okulary", "fajny",
            "крутой", "очки", "круто", "havalı", "güneş gözlüğü"
        ),
        "😘" to listOf(
            "kiss", "kissing", "kuss", "küsschen", "bussi", "bisou", "bisous", "baiser", "beso", "besito", "bacio",
            "bacino", "beijo", "beijinho", "kus", "kusje", "buziak", "całus", "поцелуй", "поцілунок", "öpücük"
        ),
        "😍" to listOf(
            "heart eyes", "in love", "verliebt", "herzaugen", "amoureux", "amoureuse", "enamorado", "enamorada",
            "innamorato", "innamorata", "apaixonado", "apaixonada", "verliefd", "zakochany", "влюблённый",
            "влюбленный", "закоханий", "aşık"
        ),
        "😡" to listOf(
            "angry", "mad", "furious", "wütend", "sauer", "wut", "verärgert", "en colère", "fâché", "colère",
            "enojado", "enfadado", "arrabbiato", "furioso", "bravo", "zangado", "boos", "kwaad", "zły", "wściekły",
            "злой", "сердитый", "злий", "kızgın", "sinirli"
        ),
        "😴" to listOf(
            "sleeping", "sleepy", "sleep", "tired", "schlafen", "schlafend", "müde", "dormir", "fatigué",
            "durmiendo", "cansado", "dormire", "stanco", "dormindo", "slapen", "moe", "śpiący", "zmęczony",
            "спящий", "сонный", "устал", "сонний", "uykulu", "yorgun"
        ),
        "💯" to listOf("hundred", "one hundred", "100", "hundert", "cent", "cien", "cento", "cem", "honderd", "sto", "сто", "yüz"),
        "👋" to listOf(
            "wave", "waving", "hello", "hi", "bye", "winken", "winkend", "hallo", "tschüss", "coucou", "salut",
            "hola", "adiós", "ciao", "olá", "tchau", "zwaaien", "hoi", "cześć", "привет", "привіт", "merhaba"
        ),
        "🙈" to listOf("monkey", "see no evil", "oops", "affe", "äffchen", "singe", "mono", "scimmia", "macaco", "aap", "małpa", "обезьяна", "мавпа", "maymun"),
        "🤗" to listOf(
            "hug", "hugging", "umarmung", "umarmen", "drücker", "câlin", "abrazo", "abbraccio", "abraço", "knuffel",
            "przytulas", "uścisk", "обнимашки", "объятия", "обійми", "sarılma"
        ),
        "🎂" to listOf(
            "birthday", "cake", "birthday cake", "geburtstag", "kuchen", "torte", "geburtstagskuchen", "anniversaire",
            "gâteau", "cumpleaños", "pastel", "tarta", "compleanno", "torta", "aniversário", "bolo", "verjaardag",
            "taart", "urodziny", "tort", "торт", "день рождения", "doğum günü", "pasta"
        ),
        "🌹" to listOf("rose", "rosa", "roos", "róża", "роза", "троянда", "gül"),
        "💪" to listOf("strong", "muscle", "flex", "stark", "muskel", "bizeps", "fort", "fuerte", "músculo", "forte", "muscolo", "sterk", "silny", "сила", "сильный", "сильний", "güçlü"),
        "👀" to listOf("eyes", "looking", "augen", "yeux", "ojos", "occhi", "olhos", "ogen", "oczy", "глаза", "очі", "gözler"),
        "🤷" to listOf("shrug", "shrugging", "schulterzucken", "keine ahnung", "haussement d'épaules", "no sé", "boh", "não sei", "geen idee", "nie wiem", "не знаю", "omuz silkme"),
        "😅" to listOf("phew", "sweat smile", "relieved", "erleichtert", "puh", "ouf", "soulagé", "uf", "aliviado", "sollevato", "opgelucht", "фух", "rahatlamış"),
        "🥳" to listOf("partying face", "party face", "partygesicht"),
        "😱" to listOf("scream", "screaming", "horrified", "schreien", "schrei", "entsetzt", "horrifié", "gritando", "horrorizado", "urlo", "gritar", "schreeuw", "krzyk", "крик", "çığlık"),
        "🤮" to listOf("vomit", "vomiting", "puke", "kotzen", "übergeben", "vomir", "vomitar", "vomitare", "overgeven", "wymioty", "рвота", "kusmak"),
        "🍺" to listOf("beer", "bier", "bière", "cerveza", "birra", "cerveja", "piwo", "пиво", "bira"),
        "☕" to listOf("coffee", "kaffee", "café", "caffè", "koffie", "kawa", "кофе", "кава", "kahve"),
        "🚗" to listOf("car", "auto", "voiture", "coche", "macchina", "carro", "samochód", "машина", "araba"),
        "🏠" to listOf("home", "house", "zuhause", "haus", "maison", "casa", "huis", "dom", "дом", "дім", "ev"),
        "✅" to listOf("check", "check mark", "done", "haken", "erledigt", "fait", "hecho", "fatto", "feito", "klaar", "gotowe", "готово", "tamamlandı"),
        "❌" to listOf("cross", "x", "kreuz", "croix", "cruz", "croce", "kruis", "krzyżyk", "крестик", "çarpı")
    )

    /** Chinese / Japanese: no spaces, so whole phrases are looked up as written. */
    private val cjk: Map<String, String> = mapOf(
        "笑脸表情" to "😊", "开心表情" to "😊", "大笑表情" to "😂", "爱心表情" to "❤️", "点赞表情" to "👍",
        "哭泣表情" to "😭", "难过表情" to "😢", "火表情" to "🔥", "生气表情" to "😡",
        "笑顔の絵文字" to "😊", "笑顔絵文字" to "😊", "ハートの絵文字" to "❤️", "ハート絵文字" to "❤️",
        "いいねの絵文字" to "👍", "泣き顔の絵文字" to "😭", "笑い泣きの絵文字" to "😂", "炎の絵文字" to "🔥"
    )

    /** Names split into normalized words, built once. */
    private val entries: List<Pair<List<String>, String>> by lazy {
        names.flatMap { (emoji, list) -> list.map { name -> name.split(' ').map(::normalize) to emoji } }
    }

    private data class Token(val text: String, val start: Int, val end: Int) {
        val norm: String = normalize(text)
    }

    private val wordRegex = Regex("[\\p{L}\\p{N}'’]+")

    /** Languages that put the name after "emoji" ("emoji cœur"); others put it before ("heart emoji"). */
    private val nameAfterLanguages = setOf("fr", "es", "it", "pt", "ro", "ca")

    /**
     * [languages]: the speech languages, primary first (device language if empty). Only used to
     * decide when the words on both sides of "emoji" are names: "merci emoji cœur".
     */
    fun replace(text: String, languages: List<String> = emptyList()): String {
        val primary = (languages.firstOrNull { it.isNotBlank() } ?: Locale.getDefault().toLanguageTag())
            .substringBefore('-').substringBefore('_').lowercase(Locale.ROOT)
        val preferAfter = primary in nameAfterLanguages
        var result = text
        for ((phrase, emoji) in cjk) result = result.replace(phrase, emoji)

        // Repeatedly: each pass converts one occurrence, positions are recomputed after it.
        repeat(20) {
            val tokens = wordRegex.findAll(result).map { Token(it.value, it.range.first, it.range.last + 1) }.toList()
            val match = findMatch(tokens, preferAfter) ?: return tidy(result)
            result = result.substring(0, match.first) + match.third + result.substring(match.second)
        }
        return tidy(result)
    }

    /** (start, end, emoji) of the first trigger with a recognizable name next to it. */
    private fun findMatch(tokens: List<Token>, preferAfter: Boolean): Triple<Int, Int, String>? {
        for ((i, token) in tokens.withIndex()) {
            if (!isTrigger(token.norm)) continue

            var best: Triple<Double, Int, Pair<Int, String>>? = null // score, words, (first token index or last, emoji)
            fun consider(score: Double, words: Int, anchorIndex: Int, emoji: String) {
                val current = best
                if (current == null || score > current.first + 0.001 || (score >= current.first - 0.001 && words > current.second)) {
                    best = Triple(score, words, anchorIndex to emoji)
                }
            }

            // Name before the trigger: "thumbs up emoji", "lachendes Smiley".
            for (len in 3 downTo 1) {
                val from = i - len
                if (from < 0) continue
                matchPhrase(tokens.subList(from, i))?.let { (score, emoji) -> consider(score, len, from, emoji) }
            }
            val before = best
            // Name after the trigger: "emoji de corazón", "emoji coeur".
            var after = i + 1
            while (after < tokens.size && tokens[after].norm in fillers) after++
            var bestAfter: Triple<Double, Int, Pair<Int, String>>? = null
            for (len in 3 downTo 1) {
                if (after + len > tokens.size) continue
                matchPhrase(tokens.subList(after, after + len))?.let { (score, emoji) ->
                    val current = bestAfter
                    if (current == null || score > current.first + 0.001 || (score >= current.first - 0.001 && len > current.second)) {
                        bestAfter = Triple(score, len, (after + len - 1) to emoji)
                    }
                }
            }

            // The clearly better fit wins; on a tie, the language's usual order.
            val useAfter = bestAfter != null && (
                before == null ||
                    bestAfter!!.first > before.first + 0.05 ||
                    (preferAfter && bestAfter!!.first >= before.first - 0.05)
                )
            if (useAfter) {
                val (_, _, info) = bestAfter!!
                return Triple(token.start, tokens[info.first].end, info.second)
            }
            if (before != null) {
                val (_, _, info) = before
                return Triple(tokens[info.first].start, token.end, info.second)
            }
        }
        return null
    }

    private fun isTrigger(word: String): Boolean =
        word in triggers || (word.length >= 5 && triggers.any { it.length >= 5 && levenshtein(word, it) <= 1 })

    /** Best (score, emoji) for these words, or null if none fits well enough. */
    private fun matchPhrase(words: List<Token>): Pair<Double, String>? {
        var best: Pair<Double, String>? = null
        for ((nameWords, emoji) in entries) {
            if (nameWords.size != words.size) continue
            var total = 0.0
            var ok = true
            for (k in nameWords.indices) {
                val score = wordScore(words[k].norm, nameWords[k])
                if (score <= 0.0) { ok = false; break }
                total += score
            }
            if (!ok) continue
            val score = total / nameWords.size
            if (best == null || score > best.first) best = score to emoji
        }
        return best
    }

    /**
     * How well a heard word fits a name word, 0 if not at all. Tolerates misheard and inflected
     * words: "glücker" / "glücklicher" for "glücklich", "lachendes" for "lachend".
     */
    private fun wordScore(heard: String, name: String): Double {
        if (heard == name) return 1.0
        val shorter = minOf(heard.length, name.length)
        val longer = maxOf(heard.length, name.length)
        if (shorter <= 3) return 0.0 // "ok", "hi", "100": exact only
        // Inflection: one is the other plus an ending.
        if (heard.startsWith(name) || name.startsWith(heard)) return 0.85
        // Shared stem: "glücker" / "glücklich".
        val prefix = heard.commonPrefixWith(name).length
        if (prefix >= 5 && prefix >= 0.7 * shorter) return 0.75
        // Misheard letters.
        val ratio = 1.0 - levenshtein(heard, name).toDouble() / longer
        return if (ratio >= 0.75) ratio * 0.9 else 0.0
    }

    /** Lower case, accents removed ("Glücklich" → "glucklich"); ß, œ and æ spelled out. */
    private fun normalize(word: String): String {
        val lower = word.lowercase(Locale.ROOT).replace('’', '\'')
            .replace("ß", "ss").replace("œ", "oe").replace("æ", "ae")
        return Normalizer.normalize(lower, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
    }

    private fun levenshtein(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val current = IntArray(b.length + 1)
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
            }
            previous = current
        }
        return previous[b.length]
    }

    /** No space before punctuation, no double spaces left behind. */
    private fun tidy(text: String): String =
        text.replace(Regex(" {2,}"), " ").replace(Regex(" ([,.!?;:])"), "$1").trim()
}
