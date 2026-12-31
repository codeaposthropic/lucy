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

// ---- Files named after a video: "Song - 4K HDR Video Singer, Singer | Film | Actor" ----

private val NOISE = Regex(
    """\b(([48]k|u?hd|hdr|hq|\d+p|\d+ ?fps|[48]k\d+fps|dolby|atmos|\d+ ?kbps|(with )?lyrics?|lyrical|full|official|music|video|audio|songs?|mv|superhit|\d0'?s|bollywood|evergreen|jukebox|remaster(ed)?|visuali[sz]er)\b[\s/]*)+""", I,
)
private val PIECES = Regex("""\s+[-–—~]+\s+|\s+(?:ft|feat|featuring)\b\.?\s*|\s{2,}|[|｜│_•:,;/&()\[\]{}"“”]+""", I)

/** The parts of everything the file says about itself. Words that only describe the video separate them too, because "|" often gets lost. */
private fun pieces(track: Track): List<String> {
    val stem = track.fileName?.substringBeforeLast('.')?.replace(NAMED_ID, "")
    return listOfNotNull(track.artist.takeIf { fold(it) !in NOBODY }, track.title, stem)
        .flatMap { it.replace(SITE, " ").replace(NOISE, " | ").split(PIECES) }
        .map { it.replace(Regex("\\s+"), " ").trim(' ', '-', '.', '#') }
        .filter { p -> fold(p).any { it.isLetter() } }.distinctBy(::fold)
}

/** Other ways to ask for a song when its tags as they stand find nothing. Most telling first. */
fun coverQueries(track: Track): List<String> {
    val p = pieces(track)
    if (p.isEmpty() || p.all { piece -> fold(piece).split(' ').all { w -> w in GENERIC || w.any(Char::isDigit) } }) return emptyList()
    // A name that lost its separators is one long part. Its first words are the title more often than not.
    fun start(words: Int) = p[0].split(' ').take(words).joinToString(" ")
    return (if (p[0].split(' ').size > 7) listOf(start(7), start(4)) else listOf(p.take(3).joinToString(" "), p.take(2).joinToString(" "), p[0])).distinct()
}

/**
 * The song a messy file name talks about. This works from the result's side: its whole title must be one
 * part of the name, and its artist must be in there too, wherever the tags put them.
 */
fun pickByName(found: List<VideoCandidate>, track: Track): VideoCandidate? {
    val parts = pieces(track).map(::normalise)
    val text = " ${fold(listOfNotNull(track.artist, track.title, track.fileName?.substringBeforeLast('.')).joinToString(" "))} "
    fun named(words: String) = words.isNotEmpty() && " $words " in text
    class Match(val song: VideoCandidate, val artists: Int, val off: Double)
    return found.mapNotNull { c ->
        val title = normalise(c.title.replace(BRACKETED, " ")).ifEmpty { normalise(c.title) }
        val size = title.split(' ').size
        val credits = c.channel.split(ARTIST_BREAK).map(::normalise).distinct()
        // A song named after its artist would fit every file of theirs.
        if (title in credits) return@mapNotNull null
        val artists = credits.filter(::named)
        val whole = parts.any { it == title || artists.any { a -> it == "$a $title" } }
        // Without a separator after it, one word is not surely the title.
        if (title.isEmpty() || !whole && (size < 2 || parts.none { it.startsWith("$title ") }) || hasSurprise(c.title, text)) return@mapNotNull null
        val off = if (track.duration > 0 && c.duration > 0) abs(c.duration - track.duration) else 999.0
        val album = normalise(c.album.replace(BRACKETED, " "))
        // Film songs exist in many lengths, all with the same cover. The less the name says, the more the length counts.
        val limit = when {
            artists.size >= 2 || artists.size == 1 && size >= 3 -> 1000.0
            artists.size == 1 -> if (whole) 200.0 else 45.0
            // Film songs are often named after the film and its actors, without a word about the singer.
            size >= 2 && album.length >= 5 && album != title && named(album) -> 120.0
            size >= 2 -> if (whole) 4.0 else 2.5
            else -> return@mapNotNull null
        }
        if (off <= limit) Match(c, artists.size, off) else null
    }.sortedWith(compareByDescending<Match> { named(normalise(it.song.album.replace(BRACKETED, " "))) && normalise(it.song.album) != normalise(it.song.title) }.thenByDescending { it.artists }.thenBy { it.off }).firstOrNull()?.song
}

fun uploadName(track: Track) = SongName("", (track.fileName?.substringBeforeLast('.') ?: "${track.artist} ${track.title}").replace('_', ' '))

/** The very video a file was made from: the same words and the same length. */
fun pickUpload(found: List<VideoCandidate>, track: Track): VideoCandidate? {
    val names = listOfNotNull(track.fileName?.substringBeforeLast('.'), "${track.artist} ${track.title}")
    return found.filter { c -> abs(c.duration - track.duration) <= 3 && names.any { similarity(it, c.title) >= 0.8 } }.maxByOrNull { c -> names.maxOf { similarity(it, c.title) } }
}

/** Asks YouTube Music for a file's song: first by its tags, then by what its name seems to say. */
suspend fun findSong(track: Track, seen: MutableMap<String, VideoCandidate> = LinkedHashMap(), search: suspend (SongName) -> List<VideoCandidate>): VideoCandidate? {
    val name = coverName(track)
    suspend fun ask(want: SongName) = search(want).onEach { seen.putIfAbsent(it.videoId, it) }
    if (name != null) {
        val found = ask(name)
        (pickCover(found, name, track.duration, track.album) ?: pickByName(found, track))?.let { return it }
    }
    for (query in coverQueries(track)) {
        ask(SongName("", query))
        pickByName(seen.values.toList(), track)?.let { return it }
    }
    return null
}

/**
 * [song] and the other cuts of it in [found], closest to [duration] first. The film, album and single
 * versions of a song share a title and a singer, and each has lyrics timed to its own length. So does the
 * official video, which often starts with an intro.
 */
fun cutsOf(song: VideoCandidate, found: Collection<VideoCandidate>, duration: Double): List<VideoCandidate> {
    // Videos are often called "Artist - Song (Official Video)".
    fun title(c: VideoCandidate) = splitArtistTitle(c.title).title.let { normalise(it.replace(BRACKETED, " ")).ifEmpty { normalise(it) } }
    fun credits(c: VideoCandidate) = c.channel.split(ARTIST_BREAK).map(::normalise).filter { it.isNotEmpty() }.toSet()
    val same = found.filter { it.videoId != song.videoId && title(it) == title(song) && credits(it).any(credits(song)::contains) && !hasSurprise(it.title, song.title) }
    return (listOf(song) + same).sortedBy { if (duration > 0) abs(it.duration - duration) else 0.0 }
}

/**
 * The names a file should have had, now that [song] is surely the same one. The artist changes when the file's
 * is not among the song's artists, and the title when it is wrong or only has "(Official Video)" and the like around it.
 * Null when the names are fine.
 */
fun rightNames(track: Track, song: VideoCandidate): SongName? {
    val title = normalise(song.title.replace(BRACKETED, " ")).ifEmpty { normalise(song.title) }
    val credits = song.channel.split(ARTIST_BREAK).map(::normalise).filter { it.isNotEmpty() }
    if (title.isEmpty() || credits.isEmpty() || title in credits) return null
    val field = " ${fold(track.artist)} "
    // Files often name one of several artists, or a group in a slightly longer form. That is right enough.
    // Unless the song's title sits in there too.
    val mixed = ' ' in title && " $title " in field
    val artist = if (!mixed && credits.any { " $it " in field || field.isNotBlank() && it.contains(field.trim()) && fold(track.artist) !in NOBODY }) track.artist else {
        // Another version of the song has other singers. The ones the file mentions are surely right.
        val text = " ${fold("${track.artist} ${track.title} ${track.fileName.orEmpty()}")} "
        val named = song.channel.split(ARTIST_BREAK).filter { it.isNotBlank() && " ${normalise(it)} " in text }
        if (named.isEmpty() || named.size == credits.size) song.channel else named.joinToString(", ") { it.trim() }
    }
    val plain = song.title.replace(BRACKETED, " ").replace(Regex("\\s+"), " ").trim().ifEmpty { song.title }.let { if (hasSurprise(song.title, it)) song.title else it }
        // "Song (Live)" is not to lose the part that sets it apart.
        .let { name -> surprises("${track.artist} ${track.title}", name).fold(name) { n, word -> "$n (${word.replaceFirstChar(Char::uppercase)})" } }
    val name = if (artist != track.artist || normalise(cleanTitle(track.title)) == title) plain else track.title
    return SongName(artist, name).takeIf { it.artist != track.artist || it.title != track.title }
}

/**
 * Names for a song that YouTube Music does not have, when it does know the singer: among the results is an artist
 * whose full name the file mentions. The title is what stands before that name, or else after it.
 */
fun namesFromFile(track: Track, found: Collection<VideoCandidate>): SongName? {
    val known = found.flatMap { it.channel.split(ARTIST_BREAK) }.map { it.trim() }.distinctBy(::normalise)
        .filter { ' ' in normalise(it) }.map { artist -> artist to Regex(normalise(artist).split(' ').joinToString("[\\s.'’-]+") { Regex.escape(it) }, I) }
    if (known.any { (_, words) -> words.containsMatchIn(track.artist) }) return null
    val nobody = fold(track.artist) in NOBODY
    val (artist, at) = known.mapNotNull { (artist, words) -> words.find(track.title)?.let { (if (artist == artist.uppercase()) it.value else artist) to it.range } }.minByOrNull { it.second.first } ?: return null
    fun tidy(s: String) = s.replace(SITE, " ").replace(NOISE, " | ").split(PIECES).map { it.trim(' ', '-', '–', '.', '#') }.firstOrNull { p -> p.any(Char::isLetter) }
    // With the singer first in the title, the artist's field holds the song.
    val title = (if (!nobody) track.artist.takeIf { at.first == 0 } else tidy(track.title.take(at.first)) ?: tidy(track.title.drop(at.last + 1))) ?: return null
    return SongName(artist, title)
}
