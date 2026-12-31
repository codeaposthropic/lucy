package app.lucy.core

import kotlin.math.roundToInt

/** Orders "2 Intro" before "10 Outro". */
val NATURAL: Comparator<String> = Comparator { a, b ->
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        if (a[i].isDigit() && b[j].isDigit()) {
            var x = i
            while (x < a.length && a[x].isDigit()) x++
            var y = j
            while (y < b.length && b[y].isDigit()) y++
            val m = a.substring(i, x).trimStart('0')
            val n = b.substring(j, y).trimStart('0')
            if (m.length != n.length) return@Comparator m.length - n.length
            m.compareTo(n).let { if (it != 0) return@Comparator it }
            i = x; j = y
        } else {
            a[i].lowercaseChar().compareTo(b[j].lowercaseChar()).let { if (it != 0) return@Comparator it }
            i++; j++
        }
    }
    (a.length - i) - (b.length - j)
}

val ALBUM_ORDER: Comparator<Track> =
    compareBy<Track> { it.discNo ?: 1 }.thenBy { it.trackNo ?: 9999 }.thenBy(NATURAL) { it.fileName ?: it.title }

data class Album(val key: String, val title: String, val artist: String, val year: Int?, val tracks: List<Track>)

fun albumKey(t: Track) = "${(t.albumArtist ?: t.artist).lowercase()}\u0000${t.album.lowercase()}"

fun sameAlbum(a: Track?, b: Track?) = a != null && b != null && a.album.isNotEmpty() && albumKey(a) == albumKey(b)

fun groupAlbums(tracks: List<Track>): List<Album> =
    tracks.filter { it.album.isNotEmpty() }.groupBy(::albumKey).map { (key, list) ->
        val sorted = list.sortedWith(ALBUM_ORDER)
        Album(key, sorted[0].album, sorted[0].albumArtist ?: sorted[0].artist, sorted[0].year, sorted)
    }.sortedWith(compareBy<Album, String>(NATURAL) { it.artist }.thenBy { it.year ?: 0 }.thenBy(NATURAL) { it.title })

enum class LibraryFilter(val label: String) { ALL("All"), LOSSLESS("Lossless"), IMPORTED("Imported"), LIKED("Liked"), DOWNLOADED("Downloaded"), HIRES("24-bit") }

val Track.isHiRes get() = lossless && (bitDepth ?: 0) >= 24

private val folded = java.util.concurrent.ConcurrentHashMap<String, String>()

/** Without accents and punctuation, so "beyonce" finds "Beyoncé". Remembered, because a search asks for every song at each letter typed. */
private fun searchable(s: String): String {
    if (folded.size > 20_000) folded.clear()
    return folded.getOrPut(s) { fold(s).ifEmpty { s.lowercase() } }
}

fun filterTracks(tracks: List<Track>, filter: LibraryFilter, query: String): List<Track> {
    val words = searchable(query).split(' ').filter { it.isNotBlank() }
    return tracks.filter { t ->
        when (filter) {
            LibraryFilter.ALL -> true
            LibraryFilter.LOSSLESS -> t.lossless
            LibraryFilter.IMPORTED -> t.kind == TrackKind.LOCAL
            LibraryFilter.LIKED -> t.liked
            LibraryFilter.DOWNLOADED -> t.kind == TrackKind.REMOTE && t.uri != null
            LibraryFilter.HIRES -> t.isHiRes
        } && (words.isEmpty() || searchable("${t.title} ${t.artist} ${t.album} ${t.genre.orEmpty()} ${t.codec}").let { text -> words.all { it in text } })
    }
}

/** Same name and size means same file, so a second import of a folder adds nothing. */
fun localTrackId(name: String, size: Long): String =
    java.security.MessageDigest.getInstance("SHA-1").digest("$name\u0000$size".toByteArray()).take(10).joinToString("", "l") { "%02x".format(it) }

fun toM3u8(playlist: Playlist, lookup: (String) -> Track?): String = buildString {
    fun line(s: String) = s.replace(Regex("[\r\n]+"), " ")
    append("#EXTM3U\n#PLAYLIST:${line(playlist.name)}\n")
    for (t in playlist.trackIds.mapNotNull(lookup)) {
        val location = t.fileName ?: t.streamUrl ?: t.previewUrl ?: continue
        append("#EXTINF:${if (t.duration > 0) t.duration.roundToInt() else -1},${line("${t.artist} - ${t.title}")}\n${line(location)}\n")
    }
}

fun <T> List<T>.moved(from: Int, to: Int): List<T> =
    if (from == to || from !in indices || to !in indices) this else toMutableList().apply { add(to, removeAt(from)) }

/** The playing item stays put at the front; everything else is shuffled behind it. */
fun <T> shuffleAround(items: List<T>, current: Int, random: kotlin.random.Random = kotlin.random.Random): List<T> =
    if (current !in items.indices) items.shuffled(random) else listOf(items[current]) + (items.take(current) + items.drop(current + 1)).shuffled(random)

fun formatTime(seconds: Double): String {
    if (!seconds.isFinite() || seconds < 0) return "0:00"
    val s = seconds.toLong()
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

fun quality(t: Track): String = when {
    t.lossless && t.sampleRate != null -> "${t.codec} ${t.bitDepth ?: 16}/${(t.sampleRate / 1000.0).let { if (it % 1 == 0.0) it.toInt().toString() else "%.1f".format(java.util.Locale.ROOT, it) }}"
    t.bitrate != null && t.bitrate > 0 -> "${t.codec} ${t.bitrate / 1000}k"
    else -> t.codec
}
