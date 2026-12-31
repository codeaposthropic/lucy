package app.lucy.data

import app.lucy.core.SpotifyTaste
import app.lucy.core.Track
import app.lucy.core.blend
import app.lucy.core.net.Deezer
import app.lucy.core.net.YouTubeAccount
import app.lucy.core.normalise
import app.lucy.core.seedArtists
import app.lucy.core.similarity
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.IOException

/** [picks] are new songs, [uploads] come from channels the owner follows, [liked] are their own likes on YouTube, [spotify] a changing handful of those on Spotify. */
data class ForYouSongs(val picks: List<Track>, val uploads: List<Track>, val liked: List<Track>, val spotify: List<Track> = emptyList()) {
    val isEmpty get() = picks.isEmpty() && uploads.isEmpty() && liked.isEmpty() && spotify.isEmpty()
}

/**
 * YouTube does not give its own recommendations to other apps, so Lucy makes hers: the owner's music likes
 * pick the artists, and Deezer's catalogue names songs that go with them. Only artist names leave the phone for Deezer.
 * [get] fetches an address; the token is null for services that must not see it.
 */
class ForYouLoader(private val get: suspend (url: String, token: String?) -> String) {
    /** Without a [token] only the Spotify likes count. Disliked songs and artists never come up. */
    suspend fun load(token: String?, spotify: SpotifyTaste = SpotifyTaste()): ForYouSongs = coroutineScope {
        val banned = spotify.bannedArtists.mapTo(HashSet(), ::normalise)
        val uploads = async { if (token == null) emptyList() else uploads(token, spotify.bannedTracks, banned) }
        val liked = if (token == null) emptyList() else liked(token)
        // The download has no dates, so a shuffle keeps the seeds and the shelf fresh.
        val shuffled = spotify.liked.shuffled()
        val seeds = (seedArtists(liked) + seedArtists(shuffled)).distinctBy(::normalise).filter { normalise(it) !in banned }
        val picks = seeds.map { async { similar(it) } }.awaitAll()
        ForYouSongs(blend(picks, liked + spotify.liked + spotify.bannedTracks, banned = banned), uploads.await(), liked, shuffled.take(30))
    }

    private suspend fun liked(token: String): List<Track> {
        val out = ArrayList<Track>()
        var page: String? = null
        // Newest first, 50 at a time. Likes can be any kind of video, so look through a few pages for music.
        repeat(4) {
            val p = YouTubeAccount.parseSongs(get("$API/videos?part=snippet,contentDetails,status&myRating=like&maxResults=50" + (page?.let { "&pageToken=${Http.enc(it)}" } ?: ""), token))
            out += p.songs
            page = p.next ?: return out
        }
        return out
    }

    /** The newest songs from followed channels, at most two each. Costs under 40 of the 10,000 daily quota units. */
    private suspend fun uploads(token: String, skip: List<Track>, banned: Set<String>): List<Track> = coroutineScope {
        val channels = YouTubeAccount.parseSubscriptions(get("$API/subscriptions?part=snippet&mine=true&order=relevance&maxResults=30", token))
        if (channels.isEmpty()) return@coroutineScope emptyList()
        val lists = YouTubeAccount.parseUploadLists(get("$API/channels?part=contentDetails&maxResults=50&id=${channels.joinToString(",")}", token))
        val gate = Semaphore(6)
        val newest = lists.map { list ->
            async {
                gate.withPermit {
                    // A channel without public uploads answers 404.
                    try { YouTubeAccount.parsePlaylist(get("$API/playlistItems?part=contentDetails&maxResults=5&playlistId=${Http.enc(list)}", token)) }
                    catch (e: HttpException) { if (e.status == 404) emptyList() else throw e }
                }
            }
        }.awaitAll().flatten().sortedByDescending { it.second }.map { it.first }.distinct().take(100)
        val songs = newest.chunked(50).flatMap { ids -> YouTubeAccount.parseSongs(get("$API/videos?part=snippet,contentDetails,status&id=${ids.joinToString(",")}", token)).songs }.associateBy { it.id }
        blend(listOf(newest.mapNotNull { songs["y$it"] }), skip, perArtist = 2, banned = banned)
    }

    /** One artist missing from Deezer, or Deezer being down, only makes the list shorter. */
    private suspend fun similar(artist: String): List<Track> = try {
        val found = Deezer.parseArtists(get("${Deezer.BASE}/search/artist?limit=5&q=${Http.enc(artist)}", null)).firstOrNull { similarity(it.second, artist) >= 0.6 }
        if (found == null) emptyList() else Deezer.parseTracks(get("${Deezer.BASE}/artist/${found.first}/radio?limit=25", null))
    } catch (_: IOException) { emptyList() } catch (_: kotlinx.serialization.SerializationException) { emptyList() }

    private companion object { const val API = "https://www.googleapis.com/youtube/v3" }
}
