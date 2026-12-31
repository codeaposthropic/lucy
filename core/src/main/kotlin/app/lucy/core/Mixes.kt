package app.lucy.core

import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.ln
import kotlin.random.Random

@Serializable
data class Mix(val id: String, val name: String, val note: String, val trackIds: List<String>)

private const val MIX = 25
private const val DAY_MS = 86_400_000L

private fun genres(t: Track) = t.genre.orEmpty().split(';', '/', ',').map { fold(it) }.filter { it.isNotEmpty() && it != "other" && it != "music" && it != "unknown" }.toSet()
private fun artistOf(t: Track) = normalise(t.artist).takeIf { it.isNotEmpty() && it != "unknown artist" }

/** Picks by weight without repeats, and never three songs by one artist in a row where that can be avoided. */
private fun draw(from: List<Pair<Track, Double>>, count: Int, random: Random): List<Track> {
    // A key of ln(u)/w sorts the way drawing without putting back would.
    val drawn = from.sortedByDescending { (_, w) -> ln(random.nextDouble().coerceAtLeast(1e-12)) / w.coerceAtLeast(1e-6) }.map { it.first }.take(count)
    return spread(drawn)
}

/** Keeps songs of one artist apart. */
fun spread(tracks: List<Track>): List<Track> {
    val left = tracks.toMutableList()
    val out = ArrayList<Track>()
    while (left.isNotEmpty()) {
        val last = out.lastOrNull()?.let(::artistOf)
        val i = left.indexOfFirst { artistOf(it) == null || artistOf(it) != last }.coerceAtLeast(0)
        out += left.removeAt(i)
    }
    return out
}

/** The day's mixes from songs on the phone. The same day always gives the same ones. */
fun dailyMixes(tracks: List<Track>, listening: Listening, day: LocalDate, now: Long): List<Mix> {
    val own = tracks.filter { it.uri != null && it.duration in 45.0..1200.0 }
    if (own.size < 12) return emptyList()
    val random = Random(day.toEpochDay())
    val all = listening.counts()
    val month = YearMonth.from(day)
    val lately = listening.counts { it == month.toString() || it == month.minusMonths(1).toString() }
    fun last(t: Track) = listening.songs[t.id]?.lastPlayed ?: 0
    fun weight(t: Track) = 1.0 + (if (t.liked) 3.0 else 0.0) + 2 * ln(1.0 + (all[t.id]?.plays ?: 0)) + (if (now - t.addedAt < 14 * DAY_MS) 1.0 else 0.0)
    val out = ArrayList<Mix>()
    fun add(id: String, name: String, note: String, songs: List<Track>) { if (songs.size >= 8) out += Mix(id, name, note, songs.map { it.id }) }

    add("daily", "Daily mix", "A bit of everything you like", draw(own.map { it to weight(it) }, MIX, random))
    val often = own.filter { (lately[it.id]?.plays ?: 0) >= 2 }.sortedByDescending { lately.getValue(it.id).plays }.take(MIX)
    add("repeat", "On repeat", "What you play most right now", often)

    // Up to three around the artists that matter most, filled up with their genres.
    val byArtist = own.filter { artistOf(it) != null }.groupBy { artistOf(it)!! }.filterValues { it.size >= 3 }
    val favourites = byArtist.entries.sortedByDescending { (_, l) -> l.sumOf(::weight) }.take(9).shuffled(random).take(3)
    for ((i, e) in favourites.withIndex()) {
        val (artist, songs) = e
        val kinds = songs.flatMap(::genres).toSet()
        val near = own.filter { artistOf(it) != artist && genres(it).any(kinds::contains) }
        val core = draw(songs.map { it to weight(it) }, if (near.size >= 6) 10 else MIX, random)
        val mix = spread((core + draw(near.map { it to weight(it) }, MIX - core.size, random)).shuffled(random))
        val name = songs[0].artist
        add("artist$i", "$name mix", if (near.size >= 6) "$name and songs like it" else "Only $name", mix)
    }
    val forgotten = own.filter { t -> now - t.addedAt > 30 * DAY_MS && now - last(t) > 45 * DAY_MS && (t.liked || (all[t.id]?.plays ?: 0) >= 2) }
    add("rediscover", "Rediscover", "Liked, and not heard for a while", draw(forgotten.map { it to weight(it) }, MIX, random))
    val unheard = own.filter { it.id !in all }
    if (all.size >= 10) add("unheard", "Not played yet", "Songs waiting for a first listen", draw(unheard.map { it to 1.0 }, MIX, random))
    return out
}

/** Songs to go on with after [last]: close in genre, artist and year, and not played just now. */
fun similarTo(last: List<Track>, tracks: List<Track>, recent: Set<String>, listening: Listening, count: Int, random: Random = Random): List<Track> {
    val seed = last.takeLast(5)
    if (seed.isEmpty()) return emptyList()
    val kinds = seed.flatMap(::genres).toSet()
    val artists = seed.mapNotNull(::artistOf).toSet()
    val years = seed.mapNotNull { it.year }
    val bpm = seed.mapNotNull { it.bpm?.takeIf { b -> b > 0 } }.lastOrNull()
    val counts = listening.counts()
    val options = tracks.filter { it.uri != null && it.id !in recent && it.duration in 45.0..1200.0 }.map { t ->
        var w = 1.0 + (if (t.liked) 1.0 else 0.0) + ln(1.0 + (counts[t.id]?.plays ?: 0)) * 0.5
        if (genres(t).any(kinds::contains)) w *= 8
        if (artistOf(t) in artists) w *= 4
        if (t.year != null && years.any { kotlin.math.abs(it - t.year) <= 4 }) w *= 1.5
        if (bpm != null && t.bpm != null && t.bpm > 0 && kotlin.math.abs(t.bpm / bpm - 1) < 0.12) w *= 1.5
        t to w
    }
    return draw(options, count, random)
}

// ---- Smart playlists ----

@Serializable
enum class SortBy(val label: String) { TITLE("A to Z"), ADDED("Newest first"), PLAYS("Most played"), LEAST("Least played"), LAST("Longest not played"), RANDOM("New order every day") }

/** A playlist that fills itself. Every rule that is set has to fit. */
@Serializable
data class SmartPlaylist(
    val id: String, val name: String,
    val liked: Boolean = false,
    /** Words to find in the artist, and in the genre. */
    val artist: String = "", val genre: String = "",
    val fromYear: Int? = null, val toYear: Int? = null,
    val addedDays: Int? = null,
    /** Not played for this many days. A song that was never played fits too. */
    val restedDays: Int? = null,
    val minPlays: Int? = null, val maxPlays: Int? = null,
    val lossless: Boolean = false,
    val sort: SortBy = SortBy.TITLE,
    val limit: Int? = null,
)

fun SmartPlaylist.fill(tracks: List<Track>, listening: Listening, now: Long): List<Track> {
    val counts = listening.counts()
    fun plays(t: Track) = counts[t.id]?.plays ?: 0
    fun last(t: Track) = listening.songs[t.id]?.lastPlayed ?: 0
    fun has(text: String, words: String) = fold(words).split(' ').filter { it.isNotEmpty() }.let { w -> val f = fold(text); w.all { it in f } }
    val fits = tracks.filter { t ->
        (!liked || t.liked) && (!lossless || t.lossless) && has(t.artist, artist) && has(t.genre.orEmpty(), genre) &&
            (fromYear == null || (t.year ?: 0) >= fromYear) && (toYear == null || (t.year ?: 9999) <= toYear) &&
            (addedDays == null || now - t.addedAt <= addedDays * DAY_MS) && (restedDays == null || now - last(t) >= restedDays * DAY_MS) &&
            (minPlays == null || plays(t) >= minPlays) && (maxPlays == null || plays(t) <= maxPlays)
    }
    val sorted = when (sort) {
        SortBy.TITLE -> fits.sortedWith(compareBy(NATURAL) { it.title })
        SortBy.ADDED -> fits.sortedByDescending { it.addedAt }
        SortBy.PLAYS -> fits.sortedByDescending(::plays)
        SortBy.LEAST -> fits.sortedBy(::plays)
        SortBy.LAST -> fits.sortedBy(::last)
        SortBy.RANDOM -> fits.sortedBy { it.id }.shuffled(Random(now / DAY_MS))
    }
    return limit?.let(sorted::take) ?: sorted
}

// ---- Browsing ----

/** Artists, genres or folders with their songs. */
data class Group(val key: String, val name: String, val tracks: List<Track>)

fun groupArtists(tracks: List<Track>): List<Group> = tracks.groupBy { fold(it.artist).ifEmpty { it.artist } }.map { (k, l) -> Group(k, l.groupingBy { it.artist }.eachCount().maxBy { it.value }.key, l) }.sortedWith(compareBy(NATURAL) { it.name })
fun groupGenres(tracks: List<Track>): List<Group> =
    tracks.flatMap { t -> t.genre.orEmpty().split(';', '/', ',').map { it.trim() }.filter { it.isNotEmpty() }.distinctBy(::fold).ifEmpty { listOf("No genre") }.map { it to t } }
        .groupBy({ fold(it.first) }, { it }).map { (k, l) -> Group(k, l[0].first, l.map { it.second }) }.sortedWith(compareBy<Group> { it.name == "No genre" }.thenBy(NATURAL) { it.name })
fun groupFolders(tracks: List<Track>): List<Group> =
    tracks.filter { it.kind == TrackKind.LOCAL }.groupBy { it.folder.orEmpty().trim('/') }.map { (k, l) -> Group(k, k.substringAfterLast('/').ifEmpty { "Other" }, l.sortedWith(compareBy(NATURAL) { it.fileName ?: it.title })) }
        .sortedWith(compareBy<Group> { it.key.isEmpty() }.thenBy(NATURAL) { it.name })
