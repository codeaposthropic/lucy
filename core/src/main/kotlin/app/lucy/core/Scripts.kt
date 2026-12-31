package app.lucy.core

import java.text.Normalizer

/**
 * Writes lyrics in letters that readers of Hindi, Nepali and English know. The words stay the same: this
 * changes the script, it does not translate. Lyrics in Devanagari, Latin and unrelated scripts are left alone.
 */
fun Lyrics.readable(): Lyrics {
    val urdu = isUrdu
    if (!urdu && lines.none { l -> l.text.any { indic(it) != null } }) return this
    return copy(lines = lines.map { it.copy(text = toDevanagari(it.text, urdu)) })
}

/**
 * Urdu, as opposed to Arabic or Persian: some of its letters exist in no other of these languages.
 * Urdu leaves out short vowels, so a version that was written in another script to begin with is better.
 */
val Lyrics.isUrdu get() = lines.any { l -> l.text.any { it in URDU_ONLY } }
private const val URDU_ONLY = "ٹڈڑںےھۓ"

fun toDevanagari(text: String, urdu: Boolean = true): String {
    val indic = if (text.any { indic(it) != null }) fromIndic(Normalizer.normalize(text, Normalizer.Form.NFC)) else text
    if (!urdu || indic.none(::isArabic)) return indic
    val line = Normalizer.normalize(indic, Normalizer.Form.NFC).replace('ي', 'ی').replace('ى', 'ی').replace('ك', 'ک').replace('ه', 'ہ').replace('ە', 'ہ')
    val words = ARABIC_WORD.findAll(line).toList()
    val punjabi = words.any { it.value in PUNJABI }
    val out = StringBuilder()
    var at = 0
    for ((i, m) in words.withIndex()) {
        val gap = line.substring(at, m.range.first)
        // The neighbours within the same part of the sentence.
        val before = words.getOrNull(i - 1)?.value?.takeIf { gap.isBlank() }
        val after = words.getOrNull(i + 1)?.takeIf { line.substring(m.range.last + 1, it.range.first).isBlank() }?.value
        val word = inContext(m.value, before, after, punjabi) ?: fromUrdu(m.value)
        // Hindi writes the ending of the future tense together with its verb, and "ne" with a pronoun.
        val joined = m.value in FUTURE && out.lastOrNull()?.let { it in "ंेोू" } == true || m.value == "نے" && before in PRONOUNS
        if (gap != " " || !joined) out.append(gap)
        out.append(word)
        at = m.range.last + 1
    }
    return out.append(line.substring(at)).toString()
        .replace('،', ',').replace('؟', '?').replace('۔', '।').replace('؛', ';')
}

// ---- Scripts of India: Unicode lays them all out like Devanagari, letter by letter ----

/** First code of the script a letter belongs to, or null. Tamil is left out: it lacks half of the letters. */
private fun indic(c: Char): Int? = (c.code and 0x7F.inv()).takeIf { it == 0x980 || it in 0xA00..0xB00 || it in 0xC00..0xD00 }

private const val GURMUKHI = 0xA00
private const val ASPIRATED = "खघछझठढथधफभ"

private fun fromIndic(text: String): String {
    val out = StringBuilder()
    var double = false
    for (c in text) {
        val block = indic(c)
        if (block == null) { out.append(c); double = false; continue }
        val s = when {
            // Addak: the next consonant is long.
            c == 'ੱ' -> { double = true; continue }
            c == 'ੰ' -> "ं"
            c == 'ੲ' -> "इ"
            c == 'ੳ' -> "उ"
            c == 'ੴ' -> "इक ओंकार"
            c == 'ੵ' -> "्य"
            c == 'ৎ' -> "त्"
            c == 'ৰ' -> "र"
            c == 'ৱ' || c == 'ୱ' -> "व"
            c == 'ୟ' -> "य"
            // Length marks that Devanagari has no use for.
            block >= 0xB00 && c.code and 0x7F in 0x55..0x57 -> ""
            else -> (0x900 + (c.code and 0x7F)).toChar().toString()
        }
        if (double && s.isNotEmpty() && s[0] in 'क'..'ह') {
            val at = ASPIRATED.indexOf(s[0])
            out.append(if (at < 0) s[0] else "कगचजटडतदपब"[at]).append('्')
        }
        double = false
        out.append(s)
    }
    return out.toString().replace("स\u093C", "श").replace("ल\u093C", "ल").replace("श\u093C", "श").replace("य\u093C", "य")
}

// ---- Urdu ----

private val FUTURE = setOf("گا", "گی", "گے")
private val PRONOUNS = setOf("میں", "تو", "تُو", "ہم", "تم", "اس", "اُس", "کس", "جس")
private val PUNJABI = setOf("نوں", "دا", "تے", "وی", "وے", "نی", "کجھ", "کدی", "تینوں", "مینوں", "توں", "تُوں", "دیاں", "ساڈے", "ساڈی", "نال", "نئیں")

/** Three very common spellings stand for two words each. The words around them mostly tell which. */
private fun inContext(word: String, before: String?, after: String?, punjabi: Boolean): String? = when (word) {
    // "I" or "in"
    "میں" -> if (punjabi || before == null || after == "نے" || before in setOf("کہ", "اور", "جو", "تو", "جب", "بھی", "پھر", "کیوں")) "मैं" else "में"
    // "you" or "then"
    "تو" -> if (after in setOf("نے", "ہی", "میرا", "میری", "میرے") || before == null && after == "ہے" || before in setOf("جو", "کہ", "اگر", "جب")) "तू" else "तो"
    // "did" or "what"
    "کیا" -> if (before == null || before in setOf("یہ", "وہ", "ہوا", "تو", "میں", "ہے", "اور", "بھی", "کا", "کی", "کے", "کو", "نے", "ہم", "تم", "پتا", "پتہ", "اب", "جانے") ||
        after != null && after !in setOf("ہے", "تھا", "ہوگا", "کرو", "کرتے", "کرتا", "جائے", "گیا")) "क्या" else "किया"
    "ہوں" -> if (after in FUTURE && after != "گا") "हों" else "हूं"
    else -> null
}

private fun isArabic(c: Char) = c in '\u0600'..'\u06FF' || c in '\u0750'..'\u077F'
private val ARABIC_WORD = Regex("[\u0621-\u0652\u0670-\u06D3\u06D5\u0768]+")
private const val ZER = '\u0650'
private const val PESH = '\u064F'
private const val ZABAR = '\u064E'
private const val SHADDA = '\u0651'
private const val JAZM = '\u0652'
private const val TANWIN = '\u064B'

private val LETTERS = mapOf(
    'ب' to "ब", 'پ' to "प", 'ت' to "त", 'ٹ' to "ट", 'ث' to "स", 'ج' to "ज", 'چ' to "च", 'ح' to "ह", 'خ' to "ख़", 'د' to "द", 'ڈ' to "ड", 'ذ' to "ज़",
    'ر' to "र", 'ڑ' to "ड़", 'ز' to "ज़", 'ژ' to "ज़", 'س' to "स", 'ش' to "श", 'ص' to "स", 'ض' to "ज़", 'ط' to "त", 'ظ' to "ज़", 'غ' to "ग़", 'ف' to "फ़",
    'ق' to "क़", 'ک' to "क", 'گ' to "ग", 'ل' to "ल", 'م' to "म", 'ن' to "न", 'ہ' to "ह", 'ۃ' to "त", 'ة' to "त", 'ݨ' to "ण",
)
private val BREATHED = mapOf('ب' to "भ", 'پ' to "फ", 'ت' to "थ", 'ٹ' to "ठ", 'ج' to "झ", 'چ' to "छ", 'د' to "ध", 'ڈ' to "ढ", 'ڑ' to "ढ़", 'ک' to "ख", 'گ' to "घ")

private fun fromUrdu(raw: String): String {
    val word = raw.replace('ۂ', 'ہ').replace('ۀ', 'ہ').replace("ا\u0653", "آ")
    val bare = word.filter { it !in '\u064B'..'\u0652' && it != '\u0670' }
    // "dard-e dil": the short e that ties two words together is written as a mark under the first.
    if (word.length > 2 && word.last() == ZER) return fromUrdu(word.dropLast(1)) + "-ए"
    MARKED[word]?.let { return it }
    WORDS[bare]?.let { return it }
    return spell(word)
}

/** Letter by letter. A vowel that Urdu does not write is not written here either. */
private fun spell(w: String): String {
    val out = StringBuilder()
    var i = 0
    /** After a consonant a vowel is a sign, elsewhere it is a letter of its own. */
    var open = false
    fun vowel(sign: String, letter: String) { out.append(if (open) sign else letter); open = false }
    fun next(k: Int = 1) = w.getOrNull(i + k)
    while (i < w.length) {
        val c = w[i]
        val last = i == w.lastIndex
        val start = i == 0
        when {
            c == 'آ' -> vowel("ा", "आ")
            c == 'ا' || c == 'ع' && start -> when {
                start && next() == ZER -> { out.append("इ"); i++ }
                start && next() == PESH -> { out.append("उ"); i++ }
                start && next() == ZABAR -> { out.append("अ"); i++ }
                start && next() == 'ا' -> { out.append("आ"); i++ }
                start && next() == 'و' -> { out.append("ओ"); i++ }
                start && next() == 'ی' && next(2) == 'ہ' -> { out.append("ए"); i++ }
                start && next() == 'ی' -> { out.append(if (i + 1 == w.lastIndex) "ई" else "ऐ"); i++ }
                start && next() == 'ے' -> { out.append("ऐ"); i++ }
                start -> out.append("अ")
                c == 'ا' -> vowel("ा", "आ")
            }
            c == 'ع' -> if (next() != 'ا' && open) vowel("ा", "अ")
            c == 'و' -> {
                val n = next()
                if (start || n == 'ا' || n == 'آ' || n == 'ے' || n == 'ی' || n == ZER || n == ZABAR || n == SHADDA) { out.append("व"); open = true } else vowel("ो", "ओ")
            }
            c == 'ؤ' -> vowel(if (next() == 'ں') "ू" else "ो", if (next() == 'ں') "ऊ" else "ओ")
            c == 'ی' -> {
                val n = next()
                when {
                    start || n == ZABAR || n == SHADDA -> { out.append("य"); open = true }
                    n == 'ا' || n == 'آ' || n == 'و' && next(2) !in listOf('ا', 'ی', 'ے') -> { if (open) out.append("ि"); out.append("य"); open = true }
                    n == 'ں' && i + 1 == w.lastIndex -> vowel("े", "ए")
                    else -> vowel("ी", "ई")
                }
            }
            c == 'ے' || c == 'ۓ' -> vowel("े", "ए")
            c == 'ئ' || c == 'ء' -> { if (next() == 'ی' && w.getOrNull(i + 2) == 'ں') { vowel("ए", "ए"); i++ } else if (last && c == 'ئ') vowel("ई", "ई") else open = false }
            // "jaanda", "thandi": n before these is written as a dot.
            c == 'ن' && !start && next() in listOf('د', 'ڈ', 'ٹ', 'ج', 'گ', 'چ') -> { out.append("ं"); open = false }
            c == 'خ' && next() == 'و' && next(2) == 'ا' -> { out.append("ख़्व"); open = true; i++ }
            c == 'ں' -> { out.append("ं"); open = false }
            c == 'ھ' -> { out.append(if (open) "्ह" else "ह"); open = true }
            // At the end of a word a silent h stands for a long a.
            c == 'ہ' && last && open -> vowel("ा", "ह")
            c == ZER -> { if (open) out.append("ि"); open = false }
            c == PESH -> { if (open) out.append("ु"); open = false }
            c == ZABAR || c == '\u0670' -> {}
            c == JAZM -> { if (open && !last) out.append("्") }
            c == TANWIN -> out.append("न")
            c == SHADDA -> {}
            next() == 'ھ' && c in BREATHED -> { out.append(BREATHED[c]); open = true; i++ }
            c in LETTERS -> {
                val s = LETTERS.getValue(c)
                if (next() == SHADDA && !start) out.append(s).append("्")
                out.append(s)
                open = true
            }
            else -> { out.append(c); open = false }
        }
        i++
    }
    return out.toString().replace("ा\u0928\u094D\u0928", "ान")
}

private fun table(text: String) = text.trim().split(Regex("\\s+")).associate { it.substringBefore('=') to it.substringAfter('=').replace('_', ' ') }

/** Words that only their marks tell apart. */
private val MARKED = table("اِس=इस اُس=उस اِن=इन اُن=उन اِک=इक تُو=तू تُوں=तूं کِیہ=की وُ=व دُور=दूर سَو=सौ جُدا=जुदा")

/** The words that songs are mostly made of, with the vowels Urdu does not show. */
private val WORDS = table(
    """
    میں=में ہے=है ہیں=हैं ہوں=हूं ہو=हो ہم=हम تم=तुम تو=तो نہ=ना نا=ना یہ=ये وہ=वो کہ=कि کو=को کا=का کی=की کے=के سے=से نے=ने پہ=पे پر=पर اور=और او=ओ اے=ऐ و=ओ
    بے=बे بھی=भी پیار=प्यार پیارا=प्यारा پیاری=प्यारी پیارے=प्यारे نہیں=नहीं نئیں=नईं نئ=नई نہیوں=नहियों ہی=ही دل=दिल دلوں=दिलों دلاں=दिलां دلبر=दिलबर دے=दे دی=दी دا=दा دیاں=दियां کوئی=कोई کوئ=कोई کیوں=क्यूं کیا=क्या
    تے=ते توں=तूं نوں=नूं کر=कर کرے=करे کریں=करें کرو=करो کروں=करूं کریے=करिए کرتا=करता کرتی=करती کرتے=करते کرنا=करना کرنے=करने کیے=किए کئے=किए کدی=कदी وجہ=वजह جو=जो جا=जा جاؤ=जाओ جاؤں=जाऊं گیا=गया گئی=गई گئے=गए گئیاں=गइयां
    ہوئی=हुई ہوا=हुआ ہوئے=हुए ہونا=होना ہونے=होने ہوتا=होता ہوتی=होती ہوتے=होते وی=वी تیرے=तेरे تیری=तेरी تیرا=तेरा تیریاں=तेरियां میرے=मेरे میری=मेरी میرا=मेरा میریاں=मेरियां تینوں=तैनूं مینوں=मैनूं سانوں=सानूं
    سب=सब یار=यार یارو=यारो یاری=यारी کبھی=कभी کب=कब تک=तक گے=गे گی=गी گا=गा غم=ग़म سی=सी دنیا=दुनिया ہر=हर چ=च حرم=हरम سن=सुन سنو=सुनो سنے=सुने سنا=सुना محبت=मोहब्बत ہن=हुण جیسے=जैसे جیسا=जैसा جیسی=जैसी
    ایسے=ऐसे ایسا=ऐसा ایسی=ऐसी کیسے=कैसे کیسا=कैसा کیسی=कैसी ویسے=वैसे سجناں=सजनां سجنا=सजना سجنی=सजनी سجن=सजन اپنے=अपने اپنا=अपना اپنی=अपनी آپ=आप اپ=आप یاد=याद یادیں=यादें یادوں=यादों دن=दिन دنوں=दिनों لے=ले لو=लो لوں=लूं لیں=लें لیے=लिए لئے=लिए لیا=लिया لینا=लेना لینے=लेने مر=मर مرنا=मरना خود=ख़ुद چہرہ=चेहरा چہرے=चेहरे
    مجھے=मुझे مجھ=मुझ تجھے=तुझे تجھ=तुझ تمہیں=तुम्हें تمہارا=तुम्हारा تمہاری=तुम्हारी تمہارے=तुम्हारे ہمیں=हमें ہمارا=हमारा ہماری=हमारी ہمارے=हमारे پھر=फिर بول=बोल بولو=बोलो اب=अब کچھ=कुछ کجھ=कुझ سہی=सही صحیح=सही اگر=अगर گر=गर مگر=मगर عشق=इश्क़ عشقا=इश्क़ा عاشق=आशिक़ عاشقی=आशिक़ी
    آنکھوں=आंखों آنکھیں=आंखें آنکھ=आंख بس=बस افسوس=अफ़सोस دوں=दूं دو=दो جاں=जां جان=जान دور=दूर کیہہ=की کیہ=की ایہہ=एह ایہ=एह اتے=उत्ते نگاہ=निगाह نگاہیں=निगाहें نگاہوں=निगाहों نام=नाम نامے=नामे اک=इक ایک=एक بیٹھے=बैठे بیٹھا=बैठा بیٹھی=बैठी درد=दर्द یا=या دیا=दिया دیے=दिए دیں=दें دینا=देना دیتا=देता دیتی=देती دیتے=देते ملا=मिला ملے=मिले ملی=मिली مل=मिल ملنا=मिलना ملنے=मिलने ملو=मिलो
    ہجر=हिज्र زندگی=ज़िंदगी زندہ=ज़िंदा جسم=जिस्म سا=सा کول=कोल گن=गुन ساتھ=साथ اس=इस ان=इन انہیں=उन्हें اسے=उसे اسی=इसी جس=जिस جن=जिन جسے=जिसे جنہیں=जिन्हें کس=किस کسی=किसी کسے=किसे کن=किन جیتا=जीता جیت=जीत آخر=आख़िर آخری=आख़िरी نال=नाल کہہ=कह کہے=कहे کہو=कहो کہوں=कहूं کہا=कहा کہتے=कहते کہتا=कहता کہتی=कहती کہنا=कहना کہانی=कहानी کہیں=कहीं
    وے=वे نکلی=निकली نکل=निकल نکلا=निकला نکلے=निकले کیتا=कीता کیتی=कीती دوست=दोस्त دوستی=दोस्ती دوستو=दोस्तो ندیا=नदिया ندی=नदी لکھ=लिख لکھا=लिखा لکھی=लिखी لکھے=लिखे لکھاں=लखां نظر=नज़र نظریں=नज़रें نظروں=नज़रों ادا=अदा جنگ=जंग حساب=हिसाब ممکن=मुमकिन وہی=वही وہیں=वहीं یہی=यही یہیں=यहीं وہاں=वहां یہاں=यहां جہاں=जहां کہاں=कहां جدوں=जदों حسن=हुस्न حسیں=हसीं حسین=हसीन تعریف=तारीफ़ ہیر=हीर کرم=करम خدا=ख़ुदा توئی=तोई
    لڑتا=लड़ता ڈھکے=ढके نقاب=नक़ाब پیا=पिया دیوانی=दीवानी دیوانہ=दीवाना دیوانے=दीवाने جی=जी جھول=झूल جھوم=झूम نچ=नच بن=बिन بنا=बिना بنے=बने لگے=लगे لگا=लगा لگی=लगी بتا=बता بتاؤ=बताओ الوداع=अलविदा انتظار=इंतज़ार مشکل=मुश्किल زمانہ=ज़माना زمانے=ज़माने تھا=था تھے=थे تھی=थी تھیں=थीं موڑ=मोड़ یوں=यूं سر=सर راضی=राज़ी خواب=ख़्वाब خوابوں=ख़्वाबों بات=बात باتیں=बातें باتوں=बातों لا=ला امر=अमर جیون=जीवन نذر=नज़र جب=जब است=अस्त دکھانے=दिखाने دکھا=दिखा دکھ=दुख دکھے=दिखे
    وعدہ=वादा وعدے=वादे وعدوں=वादों دریا=दरिया غداری=ग़द्दारी دشمن=दुश्मन قسمت=क़िस्मत ورنہ=वरना خوف=ख़ौफ़ کدھر=किधर ادھر=इधर جدھر=जिधर گل=गल امید=उम्मीद محنت=मेहनत بہت=बहुत پڑا=पड़ा لوگ=लोग لوگوں=लोगों دیکھ=देख دیکھو=देखो دیکھا=देखा دیکھی=देखी دیکھے=देखे دیکھوں=देखूं دیکھیں=देखें دیکھتا=देखता دیکھتے=देखते دیکھنا=देखना دیکھنے=देखने طرح=तरह فیر=फेर خوشی=ख़ुशी خوشیاں=ख़ुशियां خوش=ख़ुश خوشبو=ख़ुशबू خوبصورت=ख़ूबसूरत خوب=ख़ूब تمنا=तमन्ना جدا=जुदा جدائی=जुदाई سنگ=संग پہلے=पहले پہلی=पहली پہلا=पहला کیویں=किवें کتھے=कित्थे
    حسرت=हसरत گلاں=गल्लां ہور=होर الفاظ=अल्फ़ाज़ اترنا=उतरना ماں=मां نندیا=निंदिया گاؤں=गांव چھاؤں=छांव پاؤں=पांव چین=चैन قضا=क़ज़ा دست=दस्त حال=हाल صبح=सुबह شام=शाम مسافر=मुसाफ़िर رہا=रहा رہی=रही رہے=रहे رہ=रह رہو=रहो رہوں=रहूं رہیں=रहें رہنا=रहना رہتا=रहता رہتی=रहती رہتے=रहते رہوں=रहूं آرزو=आरज़ू سزا=सज़ा ذمہ=ज़िम्मा سمجھ=समझ سمجھا=समझा سمجھے=समझे کل=कल جادو=जादू ماہ=माह سینے=सीने سینہ=सीना سوچا=सोचा سوچ=सोच پاگل=पागल روح=रूह دتے=दित्ते دتا=दित्ता قصور=क़सूर سازش=साज़िश چل=चल چلے=चले چلیں=चलें چلو=चलो چلا=चला چلی=चली چلتے=चलते
    ارادہ=इरादा ارادے=इरादे ذکر=ज़िक्र فکر=फ़िक्र گلہ=गिला گلے=गले ہاتھ=हाथ ہاتھوں=हाथों جینا=जीना جینے=जीने جی=जी غریبوں=ग़रीबों چوکھٹ=चौखट بتیاں=बतियां دامن=दामन عجب=अजब عجیب=अजीब فضا=फ़ज़ा شوق=शौक़ انتہا=इंतिहा حیات=हयात پینے=पीने اٹھ=उठ اٹھا=उठा جتنے=जितने جتنا=जितना کتنے=कितने کتنا=कितना کتنی=कितनी اتنا=इतना اتنی=इतनी اتنے=इतने طوفان=तूफ़ान خبر=ख़बर مصیبت=मुसीबत قسم=क़सम ادھوری=अधूरी ادھورا=अधूरा رکھی=रखी رکھا=रखा رکھے=रखे رکھ=रख رکھو=रखो رکھنا=रखना داستاں=दास्तां منہ=मुंह
    کھو=खो یقین=यक़ीन یقیں=यक़ीं فائدہ=फ़ायदा آج=आज گھر=घर سورج=सूरज چاند=चांद ہمنشیں=हमनशीं پھول=फूल رات=रात راتیں=रातें راتوں=रातों ساری=सारी سارے=सारे سارا=सारा وقت=वक़्त بعد=बाद معلوم=मालूम معاف=माफ़ شاید=शायद مست=मस्त نشہ=नशा نشے=नशे سچ=सच سچی=सच्ची سچا=सच्चा جھوٹ=झूठ جھوٹا=झूठा جھوٹی=झूठी جھوٹے=झूठे جھوٹھی=झूठी جھوٹھے=झूठे جھوٹھا=झूठा بچھڑا=बिछड़ा بچھڑ=बिछड़ بیچ=बीच پیچھے=पीछे نیچے=नीचे اوپر=ऊपर دیر=देर شہر=शहर سفر=सफ़र ہمسفر=हमसफ़र ہمدم=हमदम صنم=सनम جنت=जन्नत جنون=जुनून سکون=सुकून سکوں=सुकूं
    قریب=क़रीब قدم=क़दम قدموں=क़दमों حق=हक़ عمر=उम्र عید=ईद عزت=इज़्ज़त عادت=आदत مرضی=मर्ज़ी غلط=ग़लत غلطی=ग़लती ٹھیک=ठीक ٹوٹے=टूटे ٹوٹا=टूटा ٹوٹ=टूट چھوڑ=छोड़ چھوڑو=छोड़ो چھپا=छुपा چپ=चुप مسکرا=मुस्कुरा بارش=बारिश ہوش=होश روز=रोज़ رو=रो رونا=रोना سو=सो لگتا=लगता لگتی=लगती لگتے=लगते ہوگا=होगा ہوگی=होगी کیونکہ=क्यूंकि لیکن=लेकिन جبکہ=जबकि بلکہ=बल्कि ابھی=अभी سبھی=सभी یعنی=यानी وفا=वफ़ा بیوفا=बेवफ़ा تاجدار=ताजदार مدینے=मदीने مدینہ=मदीना ثاقی=साक़ी ساقی=साक़ी کوثر=कौसर
    دھوپ=धूप چھائوں=छांव گھنگرو=घुंघरू چپکے=चुपके چھپانا=छुपाना چھپانے=छुपाने چھپ=छुप چھپے=छुपे صورت=सूरत صورتیں=सूरतें سرور=सुरूर خواہش=ख़्वाहिश خواہشیں=ख़्वाहिशें دلکش=दिलकश دلنشیں=दिलनशीं نکالے=निकाले نکالا=निकाला نکال=निकाल کتاب=किताब کتابوں=किताबों کتابیں=किताबें بیگانے=बेगाने بیگانہ=बेगाना بیگانی=बेगानी چکا=चुका چکی=चुकी چکے=चुके قبر=क़ब्र صبر=सब्र تاکہ=ताकि دفعہ=दफ़ा نشانی=निशानी نشان=निशान نشاں=निशां نشانہ=निशाना اج=अज्ज ہیگے=हैगे
    نور=नूर پوری=पूरी پورا=पूरा پورے=पूरे جنوں=जुनूं خون=ख़ून حضور=हुज़ूर مجبور=मजबूर مجبوری=मजबूरी مغرور=मग़रूर ضرور=ज़रूर بھول=भूल بھولے=भूले بھولا=भूला بھولی=भूली بھولنا=भूलना جگنو=जुगनू آنسو=आंसू آنسوؤں=आंसुओं بازو=बाज़ू کون=कौन موت=मौत موسم=मौसम موج=मौज دولت=दौलत اوقات=औक़ात لوٹ=लौट لوٹے=लौटे لوٹا=लौटा چھو=छू چھوا=छुआ لہو=लहू روٹھ=रूठ روٹھے=रूठे روٹھا=रूठा روٹھی=रूठी ڈوب=डूब ڈوبے=डूबे ڈوبا=डूबा گھوم=घूम چوم=चूम پوچھ=पूछ پوچھو=पूछो پوچھے=पूछे پوچھا=पूछा بوند=बूंद بوندیں=बूंदें جوان=जवान جوانی=जवानी غرور=ग़ुरूर محبوب=महबूब
    میلے=मेले میلہ=मेला بیٹا=बेटा بیٹی=बेटी کھیل=खेल دیس=देस پردیس=परदेस پردیسی=परदेसी سویرے=सवेरे سویرا=सवेरा اندھیرا=अंधेरा اندھیرے=अंधेरे اندھیروں=अंधेरों بیقرار=बेक़रार قید=क़ैद پیسہ=पैसा پیسے=पैसे غیر=ग़ैर غیروں=ग़ैरों خیر=ख़ैर فریب=फ़रेब بیخودی=बेख़ुदी بیتاب=बेताब کھیت=खेत
    گلاب=गुलाब پکار=पुकार پکارے=पुकारे پکارا=पुकारा بلا=बुला بلائے=बुलाए بھلا=भुला بھلانا=भुलाना گزر=गुज़र گزرے=गुज़रे گزرا=गुज़रा گزارا=गुज़ारा گزاری=गुज़ारी رخ=रुख़ زلف=ज़ुल्फ़ زلفیں=ज़ुल्फ़ें زلفوں=ज़ुल्फ़ों حجاب=हिजाब پھرتا=फिरता پھرتے=फिरते پھرے=फिरे پھروں=फिरूं منزل=मंज़िल منزلیں=मंज़िलें محفل=महफ़िल انسان=इंसान مٹ=मिट مٹا=मिटा مٹے=मिटे گم=गुम گمان=गुमान گناہ=गुनाह مڑ=मुड़ مڑکے=मुड़के سکھ=सुख ستارے=सितारे ستارہ=सितारा ستاروں=सितारों تارے=तारे غصہ=ग़ुस्सा حصہ=हिस्सा قصہ=क़िस्सा قصے=क़िस्से دلہن=दुल्हन دکھوں=दुखों جلدی=जल्दी صرف=सिर्फ़ پتا=पता پتہ=पता
    انجان=अनजान الزام=इल्ज़ाम اظہار=इज़हार اقرار=इक़रार انکار=इनकार اجازت=इजाज़त التجا=इल्तिजा اداس=उदास اداسی=उदासी استاد=उस्ताद ادھار=उधार اڑ=उड़ اڑے=उड़े اتر=उतर عبادت=इबादत علاج=इलाज عنایت=इनायत بنتی=बनती آنا=आना لمحہ=लम्हा لمحے=लम्हे لمحوں=लम्हों وقتوں=वक़्तों برسوں=बरसों ہمیشہ=हमेशा شہزادی=शहज़ादी مہربان=मेहरबान مہرباں=मेहरबां مہندی=मेहंदी مہمان=मेहमान کشتی=कश्ती دشمنی=दुश्मनी دنیاں=दुनियां
    اللہ=अल्लाह مولا=मौला علی=अली محمد=मोहम्मद نبی=नबी رب=रब ربا=रब्बा دعا=दुआ دعائیں=दुआएं دعاؤں=दुआओं من=मन تن=तन ہائے=हाए واہ=वाह رے=रे نی=नी ساڈی=साडी ساڈے=साडे ساڈا=साडा اساں=असां تسی=तुसी اسیں=असीं کنا=किन्ना ہانی=हानी رنجش=रंजिश ضروری=ज़रूरी زخم=ज़ख़्म دھڑکن=धड़कन کھل=खुल مشہور=मशहूर حکم=हुक्म شکر=शुक्र فقط=फ़क़त تب=तब ادھ=अध جھک=झुक رک=रुक رکے=रुके سکے=सके سکتا=सकता سکتے=सकते سکتی=सकती سکا=सका سکوں=सकूं اثر=असर نصیب=नसीब نصیبوں=नसीबों
    """,
)
