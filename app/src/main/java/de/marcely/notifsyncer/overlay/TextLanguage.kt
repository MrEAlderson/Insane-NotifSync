package de.marcely.notifsyncer.overlay

import java.util.Locale

/**
 * Tells which language a chat message is written in, offline and on every Android version: by its
 * script, and for Latin script by its common words and its special letters. It rather says nothing
 * than guess, as a wrong voice is worse than the usual one.
 */
object TextLanguage {

    /**
     * The language of [text] ("de", "en", "ru", ...), or null if it can't be told. The [expected]
     * languages (the user's own) are recognized on less evidence than any other.
     */
    fun detect(text: String, expected: Collection<String> = emptyList()): String? {
        val prose = prose(text)
        byScript(prose, expected)?.let { return it }
        val scores = scores(prose)
        val words = WORD.findAll(prose).count()

        fun enough(language: String, score: Double): Boolean =
            if (language in expected) score >= EXPECTED_SCORE
            // Anything else takes more than a borrowed word, also in a long text.
            else score >= OTHER_SCORE && score >= words * OTHER_SHARE

        val candidates = scores.entries
            .filter { enough(it.key, it.value) }
            .sortedByDescending { it.value * if (it.key in expected) EXPECTED_BONUS else 1.0 }
        val best = candidates.firstOrNull() ?: return null
        val bestWeighted = best.value * if (best.key in expected) EXPECTED_BONUS else 1.0
        // It has to stand out against every other language, also those short of enough evidence.
        val rival = scores.entries
            .filter { it.key != best.key }
            .maxOfOrNull { it.value * if (it.key in expected) EXPECTED_BONUS else 1.0 } ?: 0.0
        return best.key.takeIf { bestWeighted >= rival * MARGIN }
    }

    /** Whether nothing in [text] speaks for another language more than for [language]. */
    fun allows(text: String, language: String): Boolean {
        val prose = prose(text)
        if (prose.none { it.isLetter() }) return false
        if (prose.any { it.isLetter() && !isLatin(it.code) }) return false
        val scores = scores(prose)
        return (scores[language] ?: 0.0) >= (scores.values.maxOrNull() ?: 0.0)
    }

    private const val EXPECTED_SCORE = 0.5
    private const val OTHER_SCORE = 1.5
    private const val OTHER_SHARE = 0.2
    private const val EXPECTED_BONUS = 1.25
    private const val MARGIN = 1.2

    private val NOT_PROSE = Regex("""(?:https?://|\bwww\.|\bgeo:)\S+|\S+@\S+|[@#]\S+""", RegexOption.IGNORE_CASE)
    private val WORD = Regex("""\p{L}+(?:['’]\p{L}+)*""")

    /** [text] without addresses, mentions and tags, which say nothing about its language. */
    private fun prose(text: String) = NOT_PROSE.replace(text, " ").lowercase(Locale.ROOT)

    // ---- Scripts ---------------------------------------------------------------------------------

    private fun isLatin(codePoint: Int) = Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.LATIN

    /** The language of a text mostly in another script than Latin. */
    private fun byScript(prose: String, expected: Collection<String>): String? {
        val counts = HashMap<Character.UnicodeScript, Int>()
        var letters = 0
        var index = 0
        while (index < prose.length) {
            val codePoint = prose.codePointAt(index)
            index += Character.charCount(codePoint)
            if (!Character.isLetter(codePoint)) continue
            letters++
            val script = Character.UnicodeScript.of(codePoint)
            counts[script] = (counts[script] ?: 0) + 1
        }
        fun count(script: Character.UnicodeScript) = counts[script] ?: 0
        val kana = count(Character.UnicodeScript.HIRAGANA) + count(Character.UnicodeScript.KATAKANA)
        val han = count(Character.UnicodeScript.HAN)
        // Japanese is written in both.
        if (kana > 0 && (kana + han) * 2 > letters) return "ja"
        val script = counts.entries.maxByOrNull { it.value }?.takeIf { it.value * 2 > letters }?.key ?: return null
        fun expectedOf(vararg languages: String) = expected.firstOrNull { it in languages } ?: languages.first()
        return when (script) {
            Character.UnicodeScript.HAN -> expectedOf("zh", "ja")
            Character.UnicodeScript.HANGUL -> "ko"
            Character.UnicodeScript.CYRILLIC ->
                if (prose.any { it in "іїєґ" }) "uk" else expectedOf("ru", "uk", "bg", "sr", "mk", "be")
            Character.UnicodeScript.GREEK -> "el"
            Character.UnicodeScript.ARABIC -> expectedOf("ar", "fa", "ur")
            Character.UnicodeScript.HEBREW -> "he"
            Character.UnicodeScript.THAI -> "th"
            Character.UnicodeScript.DEVANAGARI -> expectedOf("hi", "mr", "ne")
            else -> null
        }
    }

    // ---- Latin script ----------------------------------------------------------------------------

    /** Per language: how much of [prose] speaks for it. */
    private fun scores(prose: String): Map<String, Double> {
        val scores = HashMap<String, Double>()
        fun add(languages: List<String>, weight: Double) =
            languages.forEach { scores[it] = (scores[it] ?: 0.0) + weight / languages.size }
        for (match in WORD.findAll(prose)) {
            val word = match.value.replace('’', '\'')
            // A word several languages share says less about each.
            wordLanguages[word]?.let { add(it, 1.0) }
            // Special letters, once per word.
            word.toSet().mapNotNull { letterLanguages[it] }.distinct().forEach { add(it, 0.8) }
        }
        if ('¿' in prose || '¡' in prose) add(listOf("es"), 1.0)
        return scores
    }

    private val letterLanguages: Map<Char, List<String>> = buildMap {
        fun add(letters: String, vararg languages: String) = letters.forEach { put(it, languages.toList()) }
        add("ß", "de")
        add("ä", "de", "sv", "fi")
        add("ö", "de", "sv", "fi", "tr")
        add("ü", "de", "tr")
        add("ñ", "es")
        add("áíóú", "es", "pt")
        add("ãõ", "pt")
        add("ç", "fr", "pt", "tr")
        add("èêàù", "fr", "it")
        add("œîûë", "fr")
        add("ìò", "it")
        add("ąćęłńśźż", "pl")
        add("ğışİ", "tr")
        add("å", "sv", "da", "nb")
        add("æø", "da", "nb")
        // Without these, the accents Vietnamese shares with others would pass it off as Italian.
        add("ơưạảấầẩẫậắằẳẵặẹẻẽếềểễệỉĩịọỏốồổỗộớờởỡợụủũứừửữựỳỵỷỹ", "vi")
    }

    /** Everyday words of chats, per language. */
    private val commonWords: Map<String, String> = mapOf(
        "en" to "the a an and or but is are am was were be been i you he she it we they me my your our their " +
            "this that these those what when where who how why which there here not no yes do does did done " +
            "have has had will would can could should must to of in on at for with from about just now then " +
            "so if because see get got go going come coming know think want need like good great thanks thank " +
            "please sorry hello hi hey yeah sure okay today tomorrow tonight yesterday later soon home work " +
            "time day night morning love some any all very too also still back out up down i'm it's don't " +
            "can't i'll you're that's what's let's didn't won't gonna wanna lol maybe much many more than " +
            "him her them us his its one two right well really call send meet wait",
        "de" to "der die das den dem des ein eine einen einem einer und oder aber ist sind bin bist war waren " +
            "sein ich du er sie es wir ihr mich dich mir dir uns euch mein meine dein deine kein keine nicht " +
            "ja nein doch auch noch schon nur mal so wie was wann wo wer warum wieso welche hier da dort dann " +
            "wenn weil dass habe hab hast hat haben habt hatte werde wirst wird werden kann kannst können " +
            "muss musst müssen will willst wollen soll mit von zu zum zur auf für bei nach aus über unter " +
            "vor um im am beim gut danke bitte hallo tschüss heute morgen gestern abend nacht später bald " +
            "gleich jetzt immer nie sehr viel mehr etwas nichts alles komm komme kommst kommen geh gehe gehst " +
            "gehen mach mache machst machen weiß glaube schön klar genau passt gerne gern okay servus moin " +
            "liebe grüße bis dich ne nee halt eben vielleicht schreib ruf schau schaut guck sieh warte bringst " +
            "bring brauche brauchst sag sagst",
        "fr" to "le la les un une des du et ou mais est sont suis es était je tu il elle nous vous ils elles " +
            "me te se moi toi lui mon ma mes ton ta tes notre votre ce cette ces ça cela c'est j'ai quoi " +
            "quand où qui comment pourquoi quel ici là pas ne non oui si aussi encore déjà très trop bien " +
            "bon bonne merci salut bonjour bonsoir coucou svp aujourd'hui demain hier soir matin plus moins " +
            "avec sans pour par sur sous dans chez de au aux en que qu'il parce alors donc après avant " +
            "maintenant tout rien quelque beaucoup peu avoir être fait faire vais vas va aller viens venir " +
            "peux peut veux veut dois suis j'arrive d'accord bisous",
        "es" to "el la los las un una unos unas y o pero es son soy eres estoy estás está estamos están " +
            "yo tú él ella nosotros ellos me te se mi mis tu tus su sus este esta esto ese esa eso qué que " +
            "cuándo cuando dónde donde quién quien cómo como porque aquí allí ahí no sí también ya todavía " +
            "muy mucho poco más menos bien bueno buena gracias hola adiós favor hoy mañana ayer noche tarde " +
            "luego ahora siempre nunca todo nada algo con sin para por sobre en de del al tengo tienes tiene " +
            "tenemos voy vas va vamos ir ven venir puedo puedes puede quiero quieres hacer hago haces vale " +
            "claro casa trabajo día buenos días besos",
        "it" to "il lo la i gli le un uno una e o ma è sono sei siamo io tu lui lei noi voi loro mi ti si " +
            "mio mia tuo tua questo questa quello quella cosa che quando dove chi come perché qui qua lì non " +
            "sì anche ancora già molto troppo poco più meno bene buono buona grazie ciao salve arrivederci " +
            "favore oggi domani ieri sera notte mattina dopo adesso ora sempre mai tutto niente qualcosa con " +
            "senza per su sotto in di del della al alla ho hai ha abbiamo hanno vado vai va andiamo vieni " +
            "venire posso puoi può voglio vuoi fare faccio fai allora certo casa lavoro giorno buongiorno " +
            "buonasera baci",
        "pt" to "o a os as um uma uns umas e ou mas é são sou estou está estamos estão eu tu você ele ela " +
            "nós vocês eles me te se meu minha teu tua seu sua este esta isto esse essa isso que quando onde " +
            "quem como porque porquê aqui ali aí não sim também já ainda muito pouco mais menos bem bom boa " +
            "obrigado obrigada olá oi tchau favor hoje amanhã ontem noite tarde depois agora sempre nunca " +
            "tudo nada algo com sem para por sobre em no na de do da ao tenho tens tem temos vou vais vai " +
            "vamos ir vem vir posso podes pode quero queres fazer faço fazes então claro casa trabalho dia " +
            "beijos pra tá né",
        "nl" to "de het een en of maar is zijn ben bent was waren ik jij je hij zij ze wij we jullie mij " +
            "me jou mijn jouw ons onze dit dat deze die wat wanneer waar wie hoe waarom welke hier daar niet " +
            "geen ja nee ook nog al alleen zo als dan omdat heb hebt heeft hebben had zal zult zullen kan " +
            "kun kunt kunnen moet moeten wil wilt willen met van naar op voor bij uit over onder om in aan " +
            "goed dank bedankt hallo hoi doei vandaag morgen gisteren avond nacht later straks nu altijd " +
            "nooit heel veel meer iets niets alles kom komen ga gaat gaan doe doet doen weet denk leuk " +
            "lekker graag misschien even huis werk",
        "pl" to "i w na z do to nie tak się jest są jestem jesteś ja ty on ona my wy oni mnie ciebie mój " +
            "twój nasz ten ta co kiedy gdzie kto jak dlaczego tutaj tam też jeszcze już tylko bardzo dużo " +
            "mało więcej dobrze dobry dzięki dziękuję cześć hej proszę przepraszam dzisiaj dziś jutro " +
            "wczoraj wieczorem noc później teraz zawsze nigdy wszystko nic coś bez dla po od za o mam masz " +
            "ma mamy idę idziesz idzie chodź mogę możesz może chcę chcesz robić robię robisz że bo ale czy " +
            "dom praca dzień",
        "sv" to "och att det som en ett är var jag du han hon vi ni de mig dig min din inte ja nej också " +
            "redan bara så om när vad vem hur varför här där har hade ska kan måste vill med av till på för " +
            "från efter i bra tack hej hejdå idag imorgon igår kväll natt senare nu alltid aldrig mycket " +
            "mer något inget allt kommer går gör vet tror kanske hemma jobbet",
        "da" to "og at det som en et er var jeg du han hun vi de mig dig min din ikke ja nej også allerede " +
            "bare så hvis når hvad hvem hvordan hvorfor her der har havde skal kan må vil med af til på for " +
            "fra efter i godt tak hej farvel idag imorgen igår aften nat senere nu altid aldrig meget mere " +
            "noget intet alt kommer går gør ved tror måske hjemme arbejde",
        "nb" to "og å det som en et er var jeg du han hun vi dere de meg deg min din ikke ja nei også " +
            "allerede bare så hvis når hva hvem hvordan hvorfor her der har hadde skal kan må vil med av til " +
            "på for fra etter i bra takk hei hade idag imorgen igår kveld natt senere nå alltid aldri mye " +
            "mer noe ingenting alt kommer går gjør vet tror kanskje hjemme jobben",
        "tr" to "ve bir bu şu o ben sen biz siz onlar beni seni bana sana benim senin değil evet hayır " +
            "da de daha çok az ne zaman nerede kim nasıl neden burada orada var yok ile için gibi sonra " +
            "önce şimdi her hiç şey iyi güzel teşekkürler teşekkür ederim merhaba selam lütfen bugün yarın " +
            "dün akşam gece geliyorum gel git tamam mı mi musun misin ama çünkü eğer ev iş gün",
        "vi" to "là và của không có được này đó gì cho với tôi bạn anh em chị mình đang đã sẽ rồi nhé " +
            "ở đâu bao giờ khi nào vậy thế cũng chưa về đi nhà ơi dạ vâng cảm ơn xin chào hôm nay mai " +
            "ngày tối sáng chiều một nhiều ít rất quá lắm thì mà nhưng hay hoặc nếu vì sao ai",
    )

    private val wordLanguages: Map<String, List<String>> =
        commonWords.entries
            .flatMap { (language, words) -> words.split(' ').filter { it.isNotEmpty() }.map { it to language } }
            .groupBy({ it.first }, { it.second })
            .mapValues { it.value.distinct() }
}
