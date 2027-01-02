package app.lucy.core

/** The albums Lucy puts together by herself. */
enum class Mood(val title: String, val note: String) {
    ROMANTIC("Romantic", "Love songs"),
    SAD("Sad", "Heartbreak and missing someone"),
    PARTY("Party", "Made for dancing"),
    CALM("Calm", "Soft and slow"),
    POP("Pop", "Pop songs"),
    HIPHOP("Hip-hop", "Rap and beats"),
    ROCK("Rock", "Guitars and drums"),
    ELECTRONIC("Electronic", "Synths, house and techno"),
    FOLK("Folk", "Folk and acoustic"),
    SOUL("Soul & jazz", "R&B, soul, blues and jazz"),
    DEVOTIONAL("Devotional", "Bhajans, qawwalis and gospel"),
    CLASSICAL("Classical", "Orchestra, piano and ragas"),
}

/** What the listening model can say about a song's sound, by its number for each class. The order is what [Track.sound] keeps. */
private val SOUNDS = linkedMapOf(
    "sing" to listOf(24, 249, 31), "pop" to listOf(211, 257, 261), "rap" to listOf(212, 213, 31), "rock" to listOf(214, 215, 216, 217, 218, 219, 220),
    "electronic" to listOf(234, 235, 236, 237, 238, 239, 240, 242), "folk" to listOf(228, 224, 226, 259), "soul" to listOf(221, 222, 223, 227, 230, 246),
    "sacred" to listOf(253, 254), "classical" to listOf(232, 233, 256), "calm" to listOf(273, 266, 241, 248), "sad" to listOf(272), "dance" to listOf(269, 231, 274, 271),
)

/** From the model's average for every class to the few that matter, in tenths of a thousandth. */
fun soundOf(mean: FloatArray): List<Int> = SOUNDS.values.map { l -> (l.sumOf { mean[it].toDouble() } * 10_000).toInt() }

private val TAGS = listOf(
    Mood.ROMANTIC to listOf("romantic", "romance", "love", "ballad"), Mood.SAD to listOf("sad"),
    Mood.PARTY to listOf("party", "dance", "disco", "bhangra", "club", "dancehall", "reggaeton"),
    Mood.CALM to listOf("chill", "ambient", "lo fi", "lofi", "new age", "easy listening", "sleep", "relax", "lullaby"),
    Mood.POP to listOf("pop"), Mood.HIPHOP to listOf("hip hop", "hiphop", "rap", "trap", "drill", "nephop"),
    Mood.ROCK to listOf("rock", "metal", "punk", "grunge"), Mood.ELECTRONIC to listOf("electronic", "electronica", "house", "techno", "edm", "trance", "dubstep", "drum bass", "phonk"),
    Mood.FOLK to listOf("folk", "country", "acoustic", "lok", "dohori", "singer songwriter"), Mood.SOUL to listOf("soul", "r b", "rnb", "blues", "jazz", "funk"),
    Mood.DEVOTIONAL to listOf("devotional", "bhajan", "gospel", "christian", "worship", "qawwali", "sufi", "religious"), Mood.CLASSICAL to listOf("classical", "hindustani", "carnatic", "ghazal", "opera"),
)
private val STYLES = setOf(Mood.POP, Mood.HIPHOP, Mood.ROCK, Mood.ELECTRONIC, Mood.FOLK, Mood.SOUL, Mood.DEVOTIONAL, Mood.CLASSICAL)

private val MARKS = setOf(CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK)

// Words by theme, in English, in Hindi and Nepali letters, and in Hindi and Nepali written in English letters.
private val LOVE = words("love loved lover loving kiss kisses darling baby honey sweetheart heart hearts beautiful yours forever romance",
    "प्यार इश्क इश्क़ मोहब्बत मुहब्बत दिल सनम जानम साजन सजना सजनी जान जानेमन माहिया महबूब प्रेम आशिक आशिक़ी आशिक़ माया मायालु मुटु मन तिमी तिमीलाई प्रिय प्रियतम",
    "pyar pyaar ishq mohabbat dil sanam jaanam janam sajan sajna sajni jaan jaaneman mahi mahiya mehboob prem aashiqui maya mayalu mutu timi timilai piya pyaari")
private val SORROW = words("cry crying cried tears tear goodbye lonely alone broken hurt hurts pain miss missing gone lost sad sorrow die dying sorry leave left",
    "आँसू आंसू दर्द जुदा जुदाई तन्हा तन्हाई ग़म गम रोना रोया रोए रोती बेवफ़ा बेवफा अकेला अकेले बिछड़ टूटा टूटे टूट आँसु आँशु पीडा दुख दुःख रुन्छु रोयो एक्लो एक्लै बिछोड छोडी छोडेर सम्झना",
    "aansu dard juda judaai judai tanha tanhai gham gam rona roya bewafa akela akele bichhad toota toote aasu pida dukha runchu eklo eklai bichhod chhodi samjhana samjana")
private val DANCE = words("dance dancing party club dj tonight floor shake bounce jump drop hands",
    "नाच नाचो नाचे नचदे नाचे डांस पार्टी ठुमका झूम झूमे झूमो नाचौँ नाचौं नाचम रमाइलो डीजे",
    "naach nacho nache nachde nach thumka jhoom jhoome jhumka nachaun nacham ramailo daaru daru")
private val PRAYER = words("lord jesus hallelujah praise worship amen holy saviour god",
    "भगवान प्रभु हरि राम श्याम कृष्ण शिव महादेव भोले भजन जय माँ गणेश हनुमान ईश्वर अल्लाह मौला ख़ुदा खुदा दुर्गा आरती ॐ नमः",
    "bhagwan prabhu hari ram shyam krishna shiva mahadev bhole bhajan jai ganesh hanuman ishwar allah maula khuda durga aarti om namah")

private fun words(vararg lists: String) = lists.flatMap { it.split(' ') }.mapTo(HashSet()) { clean(it) }
private fun clean(w: String) = w.lowercase().replace("़", "").trim { !it.isLetterOrDigit() && it.category !in MARKS }
private val BREAKS = Regex("[\\s,.!?।\"“”()\\-–—/]+")

/** What the words of a song are about: the share of its lines, in percent, that speak of love, sorrow, dancing and prayer. */
fun themeOf(lines: List<String>): List<Int> {
    val own = lines.filter { it.isNotBlank() }
    if (own.size < 6) return listOf(0, 0, 0, 0)
    val split = own.map { l -> l.split(BREAKS).map { clean(it.removeSuffix("'s")) } }
    return listOf(LOVE, SORROW, DANCE, PRAYER).map { set -> split.count { l -> l.any(set::contains) } * 100 / own.size }
}

/** The albums a song belongs in, from its genre tag, its words and its sound. */
fun moodsOf(t: Track): Set<Mood> {
    val out = LinkedHashSet<Mood>()
    val tag = " ${fold(t.genre.orEmpty())} "
    for ((mood, names) in TAGS) if (names.any { " $it " in tag }) out += mood
    val (love, sorrow, dance, prayer) = t.theme ?: listOf(0, 0, 0, 0)
    val s = t.sound?.takeIf { it.size == SOUNDS.size }?.let { l -> SOUNDS.keys.zip(l).toMap() }
    fun sound(k: String) = s?.get(k) ?: 0
    if (prayer >= 25 && prayer > love) out += Mood.DEVOTIONAL
    if (Mood.DEVOTIONAL !in out) {
        if (love >= 22 && love >= sorrow) out += Mood.ROMANTIC
        if (sorrow >= 18 && sorrow * 3 >= love * 2) out += Mood.SAD
    }
    if (dance >= 14 || sound("dance") >= 150 && (t.bpm ?: 0f) >= 95) out += Mood.PARTY
    if (s != null) {
        val soft = sound("calm") + sound("sad")
        val loud = sound("rock") + sound("electronic") + sound("rap") + sound("dance")
        if (soft >= 120 && soft > loud && Mood.PARTY !in out) out += Mood.CALM
        // The file's own genre knows better than any listening.
        if (out.none { it in STYLES }) {
            val (style, much) = listOf(
                Mood.HIPHOP to sound("rap"), Mood.ROCK to sound("rock"), Mood.ELECTRONIC to sound("electronic"), Mood.FOLK to sound("folk"),
                Mood.SOUL to sound("soul"), Mood.DEVOTIONAL to sound("sacred"), Mood.CLASSICAL to sound("classical"),
            ).maxBy { it.second }
            // A sung song without a strong style of its own is what people call pop.
            if (much >= 250 && much > sound("pop")) out += style else if (sound("sing") >= 30 || sound("pop") >= 60 || t.theme != null && t.hasLyrics) out += Mood.POP
        }
    }
    return out
}

/** Every album with enough songs to be worth opening. */
fun moodAlbums(tracks: List<Track>): List<Pair<Mood, List<Track>>> {
    val all = tracks.filter { it.uri != null && it.kind != TrackKind.DEMO }.map { it to moodsOf(it) }
    return Mood.entries.map { m -> m to all.filter { m in it.second }.map { it.first } }.filter { it.second.size >= 4 }
}
