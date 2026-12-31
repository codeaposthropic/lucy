package app.lucy.core

private val CONSONANTS = mapOf(
    'क' to "k", 'ख' to "kh", 'ग' to "g", 'घ' to "gh", 'ङ' to "ng", 'च' to "ch", 'छ' to "chh", 'ज' to "j", 'झ' to "jh", 'ञ' to "n",
    'ट' to "t", 'ठ' to "th", 'ड' to "d", 'ढ' to "dh", 'ण' to "n", 'त' to "t", 'थ' to "th", 'द' to "d", 'ध' to "dh", 'न' to "n",
    'प' to "p", 'फ' to "ph", 'ब' to "b", 'भ' to "bh", 'म' to "m", 'य' to "y", 'र' to "r", 'ल' to "l", 'ळ' to "l", 'व' to "v",
    'श' to "sh", 'ष' to "sh", 'स' to "s", 'ह' to "h",
)
/** With a dot below. */
private val DOTTED = mapOf('क' to "q", 'ख' to "kh", 'ग' to "gh", 'ज' to "z", 'ड' to "d", 'ढ' to "dh", 'फ' to "f")
private val VOWELS = mapOf('अ' to "a", 'आ' to "aa", 'इ' to "i", 'ई' to "ee", 'उ' to "u", 'ऊ' to "oo", 'ऋ' to "ri", 'ए' to "e", 'ऐ' to "ai", 'ओ' to "o", 'औ' to "au", 'ऑ' to "o", 'ऍ' to "e")
private val SIGNS = mapOf('ा' to "aa", 'ि' to "i", 'ी' to "ee", 'ु' to "u", 'ू' to "oo", 'ृ' to "ri", 'े' to "e", 'ै' to "ai", 'ो' to "o", 'ौ' to "au", 'ॉ' to "o", 'ॅ' to "e")
private const val HALANT = '\u094D'
private const val DOT = '\u093C'

/** The spellings everybody uses, where letter by letter gives something else. */
private val USUAL = mapOf(
    "में" to "mein", "यह" to "yeh", "ये" to "ye", "वह" to "woh", "वो" to "wo", "और" to "aur", "नहीं" to "nahin", "न" to "na", "ना" to "na", "व" to "va", "हूँ" to "hoon", "हूं" to "hoon", "क्यों" to "kyun", "क्यूँ" to "kyun", "क्यूं" to "kyun",
    "ॐ" to "om", "प्यार" to "pyaar", "तू" to "tu", "हम" to "hum", "तुम" to "tum", "म" to "ma", "र" to "ra", "छ" to "chha", "जो" to "jo", "दो" to "do", "रहा" to "raha", "रही" to "rahi", "रहे" to "rahe", "कहा" to "kaha", "कहाँ" to "kahan", "यहाँ" to "yahan", "वहाँ" to "wahan", "कहां" to "kahan", "यहां" to "yahan", "वहां" to "wahan",
)

private class Syllable(val consonant: String, var vowel: String?, val written: Boolean, var tail: String = "")

/** Devanagari in English letters, the way people type Hindi and Nepali: "tum hi ho", not "tuma hī ho". Everything else is left as it is. */
fun romanise(text: String): String {
    if (text.none { it in '\u0900'..'\u097F' }) return text
    // This form writes a letter with a dot below as two characters.
    val plain = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFC)
    return Regex("[\u0900-\u0963\u0970-\u097F\u200C\u200D]+|[०-९]+|[।॥]").replace(plain) { m ->
        val w = m.value.filter { it != '\u200C' && it != '\u200D' }
        when {
            w.isEmpty() -> ""
            w[0] in '०'..'९' -> w.map { '0' + (it - '०') }.joinToString("")
            w[0] == '।' || w[0] == '॥' -> "."
            else -> USUAL[w] ?: word(w)
        }
    }
}

val Lyrics.canBeRomanised get() = lines.any { l -> l.text.any { it in '\u0904'..'\u0939' } }

private val SOFT = setOf("r", "l", "v", "n", "m")
private fun needsVowel(before: String, end: String) = end == "y" || end in SOFT && before !in SOFT

private fun word(w: String): String {
    val s = ArrayList<Syllable>()
    var i = 0
    while (i < w.length) {
        val c = w[i]
        val base = CONSONANTS[c]
        if (base != null) {
            val dotted = w.getOrNull(i + 1) == DOT
            var sound = if (dotted) DOTTED[c] ?: base else base
            var next = i + if (dotted) 2 else 1
            // ज्ञ is said "gy".
            if (c == 'ज' && w.getOrNull(next) == HALANT && w.getOrNull(next + 1) == 'ञ') { sound = "gy"; next += 2 }
            val sign = w.getOrNull(next)
            when {
                sign == HALANT -> { s += Syllable(sound, null, true); next++ }
                sign != null && sign in SIGNS -> { s += Syllable(sound, SIGNS[sign], true); next++ }
                else -> s += Syllable(sound, "a", false)
            }
            i = next
        } else {
            when (c) {
                in VOWELS -> s += Syllable("", VOWELS[c], true)
                'ं', 'ँ' -> s.lastOrNull()?.let { it.tail += if (w.getOrNull(i + 1)?.let { n -> n in "पफबभम" } == true) "m" else "n" }
                'ः' -> s.lastOrNull()?.let { it.tail += "h" }
            }
            i++
        }
    }
    // The unwritten "a" is silent at the end of a word, unless the cluster before it can't be said without (dard, but mantra), and in the middle between two spoken vowels.
    fun spoken(k: Int) = s.getOrNull(k)?.vowel != null
    val last = s.lastIndex
    if (last > 0 && !s[last].written && s[last].tail.isEmpty() && (spoken(last - 1) || !needsVowel(s[last - 1].consonant, s[last].consonant))) s[last].vowel = null
    for (k in last - 1 downTo 1) if (!s[k].written && s[k].tail.isEmpty() && s[k - 1].tail.isEmpty() && spoken(k - 1) && spoken(k + 1) && s[k + 1].consonant.isNotEmpty()) s[k].vowel = null
    val sounds = s.count { it.vowel != null }
    return buildString {
        for ((k, x) in s.withIndex()) {
            append(x.consonant)
            val end = k == last
            append(when (val v = x.vowel) {
                null -> ""
                // Long vowels are only written double where one is alone in a closed syllable: "raat", but "mera" and "zindagi".
                "aa" -> if (sounds == 1 && !end) "aa" else "a"
                "ee" -> if (sounds == 1 && !end) "ee" else "i"
                "oo" -> if (sounds == 1 && !end) "oo" else "u"
                else -> v
            })
            append(x.tail)
        }
    }
}
