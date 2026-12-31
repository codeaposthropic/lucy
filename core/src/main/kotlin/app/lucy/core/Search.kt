package app.lucy.core

import kotlin.math.abs

/** An artist, label or channel. [id] is its channel on YouTube. [note] is its audience, as YouTube words it. */
data class Artist(val id: String, val name: String, val note: String = "", val art: String? = null) {
    /** "2.38M monthly audience" as a number, to tell people with the same name apart. */
    val audience: Double get() = Regex("""([\d.]+)\s*([KMB]?)\b""").find(note)?.let { m ->
        (m.groupValues[1].toDoubleOrNull() ?: 0.0) * when (m.groupValues[2]) { "K" -> 1e3; "M" -> 1e6; "B" -> 1e9; else -> 1.0 }
    } ?: 0.0
}

/** Everything on an artist's page. [videos] are the channel's own uploads, and [more] fetches the next of them. */
data class ArtistPage(val artist: Artist, val songs: List<Track>, val videos: List<Track>, val more: String?, val similar: List<Artist>)

/** What a search finds. [videos] are uploads that are not among the [songs]. */
data class Found(val artists: List<Artist>, val songs: List<Track>, val videos: List<Track>) {
    /** False when nothing shares a word with the search, so these are only YouTube's guesses. */
    fun fits(term: String): Boolean {
        val words = typed(term)
        // A name in another script is found by YouTube, but can't be compared here.
        if (words.any { w -> w.any { it > '\u024F' } }) return true
        val found = (artists.map { it.name } + (songs + videos).flatMap { listOf(it.title, it.artist, it.album) }).flatMap { fold(it).split(' ') }.toSet()
        return words.any { w -> found.any { sameName(w, it) } }
    }

    val isEmpty get() = artists.isEmpty() && songs.isEmpty() && videos.isEmpty()
}

/** Words people add to a search that are not part of any name. */
private val FILLER = setOf("song", "songs", "by", "lyrics", "lyric", "official", "video", "audio", "full", "mp3", "ft", "feat", "and", "new", "latest", "all")

private fun typed(term: String): List<String> {
    val words = fold(term).split(' ').filter { it.isNotEmpty() }
    return words.filter { it !in FILLER }.ifEmpty { words }
}

/** True when every word of the search is in the song's title, artist or album. */
fun names(term: String, track: Track): Boolean {
    val text = fold("${track.title} ${track.artist} ${track.album}")
    return typed(term).let { words -> words.isNotEmpty() && words.all { it in text } }
}

/** True when both are the same name, give or take spaces and a typing mistake: "me suicide sheep" is MrSuicideSheep. */
fun sameName(a: String, b: String): Boolean {
    val x = typed(a).joinToString(""); val y = typed(b).joinToString("")
    if (x.isEmpty() || y.isEmpty()) return false
    return x == y || distance(x, y) <= when (minOf(x.length, y.length)) { in 0..4 -> 0; in 5..9 -> 1; else -> 2 }
}

private fun distance(a: String, b: String): Int {
    var row = IntArray(b.length + 1) { it }
    for (i in a.indices) {
        val next = IntArray(b.length + 1)
        next[0] = i + 1
        for (j in b.indices) next[j + 1] = minOf(next[j] + 1, row[j + 1] + 1, row[j] + if (a[i] == b[j]) 0 else 1)
        row = next
    }
    return row[b.length]
}

/**
 * The artists a search can mean, best first. YouTube fills its list with loosely related ones, so apart from its
 * own first choice only names that were typed stay. One common word is not enough for the many tiny channels that have it. Among namesakes the best known comes first, and
 * a song title that some unknown channel is called too still leads to its singer.
 */
fun pickArtists(term: String, music: List<Artist>, channels: List<Artist>, limit: Int = 8): List<Artist> {
    val words = typed(term)
    fun typedIn(a: Artist) = typed(a.name).let { n -> n.isNotEmpty() && (words.containsAll(n) || n.containsAll(words) && (a.audience >= 1000 || words.size > 1)) }
    val known = music.mapTo(HashSet()) { fold(it.name) }
    // An artist's plain channel is reached through the artist, so only names that are new are added.
    val all = music + channels.filter { fold(it.name) !in known }
    val exact = all.filter { sameName(term, it.name) }.sortedByDescending { it.audience }
    return (exact.filter { it.audience >= 1000 } + music.take(1).filter { exact.isEmpty() || exact[0].audience < 1000 } + exact + all.filter(::typedIn) + music.take(1)).distinctBy { it.id }.take(limit)
}

/** The artist that was searched for by name, or null when the words look like a song. [songs] are in YouTube's order. */
fun searchedArtist(term: String, artists: List<Artist>, songs: List<VideoCandidate>): Artist? {
    val best = artists.firstOrNull()?.takeIf { sameName(term, it.name) } ?: return null
    val title = songs.firstOrNull()?.takeIf { sameName(term, cleanTitle(it.title)) && !sameName(best.name, it.channel) }
    // "Hello" is a song first, even though someone calls themselves that.
    return if (title != null && best.audience < 1e6) null else best
}

/**
 * One list of songs. [music] keeps its order, which allows for typing mistakes, except that songs with every typed
 * word come first. [apple] lends its clips to the same songs and adds the ones only it has.
 */
fun mergeSongs(term: String, music: List<Track>, apple: List<Track>): List<Track> {
    val used = HashSet<String>()
    val songs = music.map { s ->
        val twin = apple.firstOrNull { it.id !in used && sameSong(s, it) && abs(s.duration - it.duration) <= 5 }?.also { used += it.id }
        if (twin == null) s else s.copy(previewUrl = twin.previewUrl, year = twin.year, genre = twin.genre)
    }
    // Apple answers with something for nearly everything, so its own finds have to match.
    val (named, other) = (songs + apple.filter { it.id !in used && names(term, it) }).partition { names(term, it) }
    return (named + other).distinctBy { it.id }
}

/** Uploads that [songs] does not have yet. */
fun onlyVideos(videos: List<Track>, songs: List<Track>): List<Track> {
    val ids = songs.mapTo(HashSet()) { it.id }
    return videos.filter { v -> v.id !in ids && songs.none { sameSong(it, v) } }.distinctBy { it.id }
}

private fun sameSong(a: Track, b: Track) =
    similarity(a.title, b.title) >= 0.75 && !hasSurprise(a.title, b.title) && !hasSurprise(b.title, a.title) && similarity(a.artist, b.artist) >= 0.4

/** A song from YouTube Music. The id is the same as in For you, so a song is known to Lucy only once. */
fun VideoCandidate.asSong(title: String = this.title, artist: String = channel) = Track(
    id = "y$videoId", kind = TrackKind.REMOTE, title = title, artist = artist, album = album, duration = duration.toDouble(),
    coverUrl = art ?: "https://i.ytimg.com/vi/$videoId/mqdefault.jpg", pageUrl = "https://www.youtube.com/watch?v=$videoId",
)

/** An upload on [by]'s own channel. "Artist - Song" is the usual title, but some put themselves last. */
fun VideoCandidate.asUpload(by: String): Track = splitArtistTitle(title, by).let { if (sameName(it.title, by)) asSong(it.artist, by) else asSong(it.title, it.artist) }

/** An upload by anyone. Which half of its title is the artist is only certain when [artists] or the channel say so. */
fun VideoCandidate.asVideo(artists: List<Artist>): Track {
    val by = cleanChannel(channel)
    val split = splitArtistTitle(title, by)
    fun known(name: String) = sameName(name, by) || artists.any { sameName(name, it.name) }
    return when { known(split.artist) -> asSong(split.title, split.artist); known(split.title) -> asSong(split.artist, split.title); else -> asSong(cleanTitle(title), by) }
}
