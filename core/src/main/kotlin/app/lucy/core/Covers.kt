package app.lucy.core

import kotlin.math.abs

/** Finding a YouTube picture for a file on the phone. A missing cover is better than a wrong one, so doubt means no. */

private val I = RegexOption.IGNORE_CASE
private val SITE = Regex("""\b(www\.)?[\w-]+\.(com|net|org|info|io|cc)\b""", I)
private val RIP = Regex("""[(\[]?\b(\d{2,3}\s?k(bps)?|mp3)\b[)\]]?""", I)
private val NAMED_ID = Regex("""\[([\w-]{11})]$""")
private val NOBODY = setOf("", "unknown artist", "unknown", "various artists", "various", "artist")
private val GENERIC = setOf("track", "audio", "aud", "recording", "record", "rec", "voice", "ptt", "unknown", "untitled", "new", "sound", "whatsapp", "music", "song", "title")
private val NUMBERED = Regex("""(track|audio|title) ?\d+""")
private val ARTIST_BREAK = Regex("""\s*[,;/&+]\s*|\s+(?:feat|ft|featuring|and|x|vs)\b\.?\s*""", I)
private val BRACKETED = Regex("""[(\[{][^()\[\]{}]*[)\]}]""")

/** Downloaders often leave the video's id at the end of the file name: "Song [dQw4w9WgXcQ].mp3". */
fun videoIdInName(fileName: String?): String? {
    val id = NAMED_ID.find(fileName?.substringBeforeLast('.')?.trim() ?: return null)?.groupValues?.get(1) ?: return null
    // "[Performance]" is a word, not an id.
    return id.takeIf { s -> s.drop(1).any { it.isUpperCase() || it.isDigit() } }
}

/** What to search for, or null when the file says nothing about the song ("AUD-20240101-WA0003"). */
fun coverName(track: Track): SongName? {
    fun tidy(s: String) = cleanTitle(s.replace('_', ' ').trim().replace(NAMED_ID, "").replace(SITE, " ").replace(RIP, " ")).trim(' ', '-', '–', '—', '|', '.')
    val artist = track.artist.replace('_', ' ').replace(SITE, " ").trim().let { a -> if (fold(a) in NOBODY) "" else cleanChannel(a) }
    val title = tidy(track.title)
    val words = fold(title).split(' ').filter { it.isNotEmpty() }
    if (words.isEmpty()) return null
    if (artist.isEmpty() && words.all { w -> w in GENERIC || w.any(Char::isDigit) }) return null
    if (NUMBERED.matches(fold(title))) return null
    val split = splitArtistTitle(title, artist)
    // "Song - Live" by someone else is not a song called "Live"; only trust the split when it agrees with the tag.
    return if (split.title.isNotEmpty() && (artist.isEmpty() || similarity(split.artist, artist) >= 0.5)) split else SongName(artist, title)
}

/** The best result that is surely this song, or null. The one from [album] wins over a single or a compilation. */
fun pickCover(found: List<VideoCandidate>, want: SongName, duration: Double, album: String = ""): VideoCandidate? {
    val sure = rankCandidates(found, want, duration).filter { isSameSong(it, want, duration) }
    return sure.firstOrNull { similarity(it.album, album) >= 0.6 } ?: sure.firstOrNull()
}

private fun isSameSong(c: VideoCandidate, want: SongName, duration: Double): Boolean {
    if (hasSurprise(c.title, want.title)) return false
    val title = fold(c.title)
    val all = title + " " + fold(cleanChannel(c.channel))
    fun words(s: String) = normalise(s).split(' ').filter { it.isNotEmpty() }
    fun hits(words: List<String>, text: String): Int {
        val set = text.split(' ').toSet()
        // Chinese, Japanese and Korean do not put spaces between words.
        return words.count { w -> w in set || w.any { it.code >= 0x2E80 } && w in text }
    }
    val song = words(want.title.replace(BRACKETED, " ")).ifEmpty { words(want.title) }
    if (song.isEmpty() || hits(song, all) < if (song.size <= 3) song.size.toDouble() else song.size * 0.75) return false

    val artists = want.artist.split(ARTIST_BREAK).map(::words).filter { it.isNotEmpty() }
    // Files are sometimes named "Song - Artist", so either half may be the one in the video's title.
    if (hits(song, title) == 0 && artists.none { hits(it, title) == it.size }) return false
    if (artists.isNotEmpty() && artists.none { hits(it, all) == it.size }) return false

    val known = duration > 0 && c.duration > 0
    // Videos add intros and outros. Without an artist the length is the only other evidence.
    return if (artists.isEmpty()) known && abs(c.duration - duration) <= 5 else !known || abs(c.duration - duration) <= 45
}
