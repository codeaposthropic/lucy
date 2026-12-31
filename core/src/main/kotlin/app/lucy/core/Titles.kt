package app.lucy.core

import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.min

private val I = RegexOption.IGNORE_CASE
private val JUNK = Regex(
    """\b(official|video|audio|lyrics?|visuali[sz]er|4k|8k|hd|hq|uhd|1080p|720p|remaster(ed)?( \d{4})?|full (song|album)|m/?v|explicit|clean|letra|colou?r coded|high quality|free download|out now|premiere)\b""", I,
)
private val BRACKETS = Regex("""[(\[{【「]([^()\[\]{}【】「」]*)[)\]}】」]""")
private val TAIL = Regex("""\s[|｜•]\s.*$""")
private val TRAILING_VIDEO = Regex("""\s+(official\s+)?(music\s+|lyrics?\s+|4k\s+|hd\s+)?(video|audio|visuali[sz]er)\s*(hd|hq|4k)?\s*$""", I)
private val TRAILING_JUNK = Regex("""\s+(hd|hq|4k|lyrics)\s*$""", I)

/** "Artist - Song [Official 4K Video] (Lyrics)" becomes "Artist - Song". */
fun cleanTitle(title: String): String {
    var out = Normalizer.normalize(title, Normalizer.Form.NFKC)
    out = BRACKETS.replace(out) { if (JUNK.containsMatchIn(it.groupValues[1])) " " else it.value }
    out = TAIL.replace(out) { if (JUNK.containsMatchIn(it.value)) "" else it.value }
    out = out.replace(TRAILING_VIDEO, "").replace(TRAILING_JUNK, "")
    return out.replace(Regex("\\s+"), " ").replace(Regex("""\s*[-–—|:]\s*$"""), "").trim()
}

fun cleanChannel(channel: String): String {
    var out = channel.replace(Regex("""\s*-\s*Topic$""", I), "")
    if (out.endsWith("VEVO", true)) out = out.dropLast(4).replace(Regex("([a-z])([A-Z])"), "$1 $2")
    return out.replace(Regex("""\s+(official|music)$""", I), "").trim()
}

data class SongName(val artist: String, val title: String)

fun splitArtistTitle(title: String, channel: String = ""): SongName {
    val cleaned = cleanTitle(title)
    val parts = Regex("""^(.+?)\s+[-–—]\s+(.+)$""").find(cleaned) ?: return SongName(cleanChannel(channel), cleaned)
    return SongName(parts.groupValues[1].trim(), parts.groupValues[2].trim().trim('"', '“', '”'))
}

private val FEATURING = Regex("""\b(feat|ft|featuring)\b.*$""", I)
fun normalise(s: String): String = fold(s.replace(FEATURING, ""))

/** Lower case, no accents or punctuation, one space between words. Written out by hand, because it runs for every song on every search. */
fun fold(s: String): String {
    val plain = if (s.all { it.code < 128 }) s else Normalizer.normalize(s, Normalizer.Form.NFKD)
    val out = StringBuilder(plain.length + 8)
    var gap = false
    var i = 0
    while (i < plain.length) {
        val c = plain.codePointAt(i)
        i += Character.charCount(c)
        when {
            // An accent. The vowel signs of Hindi and Nepali are marks too, but there they are half of the word.
            c in 0x300..0x36F || c == '\''.code || c == '’'.code -> {}
            c == '&'.code -> { if (out.isNotEmpty()) out.append(' '); out.append("and"); gap = true }
            isWord(c) -> { if (gap && out.isNotEmpty()) out.append(' '); gap = false; out.appendCodePoint(c) }
            else -> gap = true
        }
    }
    return out.toString().lowercase()
}

private fun isWord(c: Int) = Character.isLetter(c) || when (Character.getType(c).toByte()) {
    Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER, Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> true
    else -> false
}

/** Word overlap, 0 to 1. */
fun similarity(a: String, b: String): Double {
    val x = normalise(a).split(' ').filter { it.isNotEmpty() }.toSet()
    val y = normalise(b).split(' ').filter { it.isNotEmpty() }.toSet()
    if (x.isEmpty() || y.isEmpty()) return 0.0
    return 2.0 * x.count { it in y } / (x.size + y.size)
}

fun matchTrack(want: SongName, tracks: List<Track>): Track? =
    tracks.mapNotNull { t ->
        val title = similarity(want.title, t.title)
        if (title < 0.5) return@mapNotNull null
        t to title * 0.65 + (if (want.artist.isEmpty()) 0.5 else similarity(want.artist, t.artist)) * 0.35
    }.filter { it.second >= 0.6 }.maxByOrNull { it.second }?.first

private val SURPRISES = listOf("live", "cover", "karaoke", "remix", "sped up", "slowed", "reaction", "instrumental", "8d", "nightcore", "jhankar", "lofi", "lo fi")

private fun has(text: String, word: String) = Regex("\\b$word\\b", I).containsMatchIn(text)

/** True for a live, cover or slowed version nobody asked for. */
fun hasSurprise(title: String, wanted: String) = surprises(title, wanted).isNotEmpty()

fun surprises(title: String, wanted: String) = SURPRISES.filter { has(title, it) && !has(wanted, it) }

/** Full-song upload first: right length, artist or Topic channel, no live or cover surprises. */
fun rankCandidates(list: List<VideoCandidate>, want: SongName, duration: Double?): List<VideoCandidate> {
    return list.withIndex().sortedByDescending { (i, c) ->
        var s = similarity(cleanTitle(c.title), "${want.artist} ${want.title}") * 2 + similarity(cleanChannel(c.channel), want.artist) * 1.5
        if (c.channel.endsWith("- Topic")) s += 0.8
        for (w in SURPRISES) if (has(c.title, w) && !has(want.title, w)) s -= 2.5
        if (duration != null && duration > 0 && c.duration > 0) s -= min(2.0, abs(c.duration - duration) / 20)
        s - i * 0.05
    }.map { it.value }
}

private val VIDEO_ID = Regex("[\\w-]{11}")

fun parseVideoId(input: String): String? {
    val text = input.trim()
    if (VIDEO_ID.matches(text)) return text
    val url = runCatching { java.net.URI(if (text.startsWith("http", true)) text else "https://$text") }.getOrNull() ?: return null
    val host = url.host?.lowercase()?.replace(Regex("^(www|m|music)\\."), "") ?: return null
    val path = url.path.orEmpty()
    val id = when (host) {
        "youtu.be" -> path.drop(1).substringBefore('/')
        "youtube.com", "youtube-nocookie.com" ->
            url.rawQuery?.split('&')?.firstOrNull { it.startsWith("v=") }?.drop(2)
                ?: Regex("^/(?:shorts|embed|live|v)/([\\w-]{11})").find(path)?.groupValues?.get(1)
        else -> null
    }
    return id?.takeIf { VIDEO_ID.matches(it) }
}
