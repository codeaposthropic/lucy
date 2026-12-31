package app.lucy.core.net

import app.lucy.core.SpotifyTaste
import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.core.splitArtistTitle
import kotlinx.serialization.json.JsonElement

/** The parts of YouTube's Data API that need the owner's own sign-in, and the similar-songs lookup. */
object YouTubeAccount {
    private const val MUSIC = "10"
    /** Shorter is a Short or a teaser, longer is a whole concert or a mix. */
    private val SONG_SECONDS = 60..900

    data class Page(val songs: List<Track>, val next: String?)

    /** Full songs only: YouTube's Music category, at song length, and still public. */
    fun parseSongs(body: String): Page {
        val root = JSON.parseToJsonElement(body)
        return Page(root.at("items").arr().orEmpty().mapNotNull(::song), root.at("nextPageToken").str())
    }

    private fun song(e: JsonElement): Track? {
        val id = e.at("id").str() ?: return null
        val s = e.at("snippet")
        if (s.at("categoryId").str() != MUSIC || e.at("status", "privacyStatus").str() == "private") return null
        val seconds = runCatching { java.time.Duration.parse(e.at("contentDetails", "duration").str()).seconds }.getOrDefault(0)
        if (seconds !in SONG_SECONDS) return null
        val name = splitArtistTitle(s.at("title").str() ?: return null, s.at("channelTitle").str().orEmpty())
        return Track(
            id = "y$id", kind = TrackKind.REMOTE, title = name.title, artist = name.artist, duration = seconds.toDouble(),
            year = s.at("publishedAt").str()?.take(4)?.toIntOrNull(),
            // "medium" is 16:9 without black bars, so the square crop stays clean.
            coverUrl = s.at("thumbnails", "maxres", "url").str() ?: s.at("thumbnails", "medium", "url").str(),
            pageUrl = "https://www.youtube.com/watch?v=$id",
        )
    }

    fun parseSubscriptions(body: String): List<String> =
        JSON.parseToJsonElement(body).at("items").arr().orEmpty().mapNotNull { it.at("snippet", "resourceId", "channelId").str() }

    /** The playlist that holds each channel's uploads. */
    fun parseUploadLists(body: String): List<String> =
        JSON.parseToJsonElement(body).at("items").arr().orEmpty().mapNotNull { it.at("contentDetails", "relatedPlaylists", "uploads").str()?.takeIf(String::isNotEmpty) }

    /** Video id and publishing time. ISO times sort as text. */
    fun parsePlaylist(body: String): List<Pair<String, String>> = JSON.parseToJsonElement(body).at("items").arr().orEmpty().mapNotNull {
        val d = it.at("contentDetails")
        (d.at("videoId").str() ?: return@mapNotNull null) to (d.at("videoPublishedAt").str() ?: return@mapNotNull null)
    }
}

/** Deezer's open catalogue: which songs go well with an artist. No account and no key. */
object Deezer {
    const val BASE = "https://api.deezer.com"

    fun parseArtists(body: String): List<Pair<Long, String>> = JSON.parseToJsonElement(body).at("data").arr().orEmpty().mapNotNull {
        (it.at("id").num()?.toLong() ?: return@mapNotNull null) to (it.at("name").str() ?: return@mapNotNull null)
    }

    /** Names and covers only. The clips are left out because their addresses expire. */
    fun parseTracks(body: String): List<Track> = JSON.parseToJsonElement(body).at("data").arr().orEmpty().mapNotNull {
        Track(
            id = "d${it.at("id").num()?.toLong() ?: return@mapNotNull null}", kind = TrackKind.REMOTE,
            title = it.at("title").str() ?: return@mapNotNull null, artist = it.at("artist", "name").str() ?: return@mapNotNull null,
            album = it.at("album", "title").str().orEmpty(), duration = it.at("duration").num() ?: 0.0,
            coverUrl = it.at("album", "cover_xl").str() ?: it.at("album", "cover_medium").str(),
        )
    }
}

/** YourLibrary.json from the data download that Spotify gives every user. A live connection is not an option: see docs/spotify.md. */
object SpotifyExport {
    const val FILE = "YourLibrary.json"

    /** Null when this is some other file. */
    fun parse(body: String): SpotifyTaste? {
        val root = JSON.parseToJsonElement(body)
        if (listOf("tracks", "bannedTracks", "bannedArtists").none { root.at(it).arr() != null }) return null
        return SpotifyTaste(songs(root.at("tracks")), songs(root.at("bannedTracks")), root.at("bannedArtists").arr().orEmpty().mapNotNull { it.at("name").str() ?: it.at("artist").str() })
    }

    private fun songs(list: JsonElement?): List<Track> = list.arr().orEmpty().mapNotNull {
        val title = it.at("track").str() ?: it.at("name").str() ?: return@mapNotNull null
        val artist = it.at("artist").str() ?: return@mapNotNull null
        Track("s" + (it.at("uri").str()?.substringAfterLast(':') ?: "$artist|$title"), TrackKind.REMOTE, title, artist, it.at("album").str().orEmpty())
    }.distinctBy { it.id }
}
