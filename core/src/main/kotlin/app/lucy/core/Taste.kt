package app.lucy.core

import kotlinx.serialization.Serializable

private val GUESTS = Regex("""\s*(,|\bfeat\.?\s|\bft\.?\s|\sx\s).*$""", RegexOption.IGNORE_CASE)

/**
 * The artists to look for similar songs from: half are the most liked, half the most recently liked,
 * so the list follows a new obsession without forgetting old favourites. [liked] is newest first.
 */
fun seedArtists(liked: List<Track>, count: Int = 6): List<String> {
    val names = liked.map { it.artist.replace(GUESTS, "").trim() }.filter { normalise(it).isNotEmpty() }
    val groups = names.groupBy(::normalise)
    val favourites = groups.entries.sortedByDescending { it.value.size }.map { it.key }
    val recent = groups.keys
    return (favourites.take(count - count / 2) + recent + favourites).distinct().take(count).map { groups.getValue(it).first() }
}

private fun songKey(t: Track) = normalise(cleanTitle(t.title).replace(Regex("""\s*[(\[].*$"""), "")) + "|" + normalise(t.artist.replace(GUESTS, ""))

/** Takes one song from each list in turn. Skips songs already [known], doubles, artists in [banned] (normalised names), and more than [perArtist] by one artist. */
fun blend(lists: List<List<Track>>, known: List<Track>, limit: Int = 30, perArtist: Int = 3, banned: Set<String> = emptySet()): List<Track> {
    val seen = known.mapTo(HashSet(), ::songKey)
    val artists = HashMap<String, Int>()
    val out = ArrayList<Track>()
    for (i in 0 until (lists.maxOfOrNull { it.size } ?: 0)) for (list in lists) {
        val t = list.getOrNull(i) ?: continue
        val artist = normalise(t.artist)
        if (out.size >= limit) return out
        if (artist in banned || normalise(t.artist.replace(GUESTS, "")) in banned) continue
        if ((artists[artist] ?: 0) >= perArtist || !seen.add(songKey(t))) continue
        artists.merge(artist, 1, Int::plus)
        out += t
    }
    return out
}

/** Likes and dislikes brought over from Spotify's data download. */
@Serializable
data class SpotifyTaste(val liked: List<Track> = emptyList(), val bannedTracks: List<Track> = emptyList(), val bannedArtists: List<String> = emptyList(), val addedAt: Long = 0) {
    val isEmpty get() = liked.isEmpty() && bannedTracks.isEmpty() && bannedArtists.isEmpty()
}
