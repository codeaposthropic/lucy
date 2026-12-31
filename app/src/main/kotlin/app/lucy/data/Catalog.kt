package app.lucy.data

import app.lucy.core.Artist
import app.lucy.core.ArtistPage
import app.lucy.core.Found
import app.lucy.core.Lookup
import app.lucy.core.SongName
import app.lucy.core.Track
import app.lucy.core.VideoCandidate
import app.lucy.core.asSong
import app.lucy.core.asUpload
import app.lucy.core.asVideo
import app.lucy.core.blend
import app.lucy.core.net.Archive
import app.lucy.core.net.Audius
import app.lucy.core.net.ITunes
import app.lucy.core.net.YouTube
import app.lucy.core.net.YouTubeArtists
import app.lucy.core.net.YouTubeMusic
import app.lucy.core.mergeSongs
import app.lucy.core.normalise
import app.lucy.core.onlyVideos
import app.lucy.core.pickArtists
import app.lucy.core.rankCandidates
import app.lucy.core.sameName
import app.lucy.core.searchedArtist
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.SerializationException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

class NoVideosException : IOException("YouTube returned no videos for this song")

/** Every online source lives here. Delete a block and its Discover section, and the rest of Lucy still works. */
class Catalog(private val youtubeKey: () -> String) {
    private class Entry(val at: Long, val value: Any)
    private val cache = ConcurrentHashMap<String, Entry>()

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T : Any> cached(key: String, minutes: Int, load: suspend () -> T): T {
        val now = System.currentTimeMillis()
        cache[key]?.let { if (now - it.at < minutes * 60_000L) return it.value as T }
        return load().also {
            if (cache.size > 200) cache.clear()
            cache[key] = Entry(now, it)
        }
    }

    // Charts and metadata, with official square covers and 30 second clips.
    suspend fun search(term: String, limit: Int = 30): List<Track> = cached("i$limit:$term", 60) {
        ITunes.parse(Http.text("https://itunes.apple.com/search?media=music&entity=song&limit=$limit&term=${Http.enc(term)}")).distinctBy { "${it.title}|${it.artist}".lowercase() }
    }

    // Artists, labels and channels, and everything they released on YouTube.
    private suspend fun ask(url: String, json: String) = Http.text(url, mapOf("User-Agent" to Http.DESKTOP), json = json)

    /**
     * Everything on YouTube that a search can mean. YouTube Music knows artists and songs, and copes with typing
     * mistakes; ordinary YouTube has the uploads and channels it lacks. Apple only adds clips. One answer is enough.
     */
    suspend fun find(term: String): Found = coroutineScope {
        suspend fun <T> attempt(load: suspend () -> T): Result<T> = try { Result.success(load()) }
            catch (e: IOException) { Result.failure(e) } catch (e: SerializationException) { Result.failure(e) }
        val people = async { attempt { cached("p:$term", 60) { YouTubeArtists.parseArtists(ask(YouTubeArtists.SEARCH, YouTubeArtists.artistsRequest(term))) } } }
        val music = async { attempt { musicSongs(term) } }
        val plain = async { attempt { cached("w:$term", 60) { ask(YouTubeArtists.SEARCH, YouTubeArtists.allRequest(term)).let { YouTubeArtists.parseVideos(it) to YouTubeArtists.parseChannels(it) } } } }
        val clips = async { attempt { search(term) } }
        val answers = listOf(people.await(), music.await(), plain.await(), clips.await())
        if (answers.all { it.isFailure }) throw answers[1].exceptionOrNull()!!
        val songs = music.await().getOrDefault(emptyList())
        val (uploads, channels) = plain.await().getOrDefault(emptyList<VideoCandidate>() to emptyList())
        val apple = clips.await().getOrDefault(emptyList())
        val artists = pickArtists(term, people.await().getOrDefault(emptyList()), channels)
        val who = searchedArtist(term, artists, songs)
        // Someone's name alone asks for their songs, and all of them, not for whatever else has that word in it.
        val page = who?.let { attempt { artist(it) }.getOrNull() }?.takeIf { it.songs.isNotEmpty() || it.videos.isNotEmpty() }
        if (page != null) return@coroutineScope Found(artists, mergeSongs(term, page.songs, apple.filter { sameName(page.artist.name, it.artist) }), onlyVideos(page.videos, page.songs))
        val merged = mergeSongs(term, songs.map { it.asSong() }, apple)
        Found(artists, merged, onlyVideos(uploads.map { it.asVideo(artists) }, merged))
    }

    suspend fun artist(artist: Artist): ArtistPage = cached("ap:${artist.id}", 60) {
        coroutineScope {
            val page = YouTubeArtists.parsePage(ask(YouTubeArtists.BROWSE, YouTubeArtists.pageRequest(artist.id)), artist.id)
            val name = page.artist.name.ifEmpty { artist.name }
            // The page itself lists five songs without their length.
            val songs = async { page.list?.let { try { YouTubeArtists.parseSongList(ask(YouTubeArtists.BROWSE, YouTubeArtists.pageRequest(it))) } catch (_: IOException) { null } }?.ifEmpty { null } ?: page.songs }
            val (videos, more) = try { uploads(name, YouTubeArtists.uploadsRequest(page.channel)) } catch (e: IOException) { if (page.songs.isEmpty()) throw e else emptyList<Track>() to null }
            val all = songs.await().map { it.asSong() }
            ArtistPage(page.artist.copy(name = name, note = artist.note.ifEmpty { page.artist.note }, art = artist.art ?: page.artist.art), all, onlyVideos(videos, all), more, page.similar)
        }
    }

    /** The next uploads on an artist's page. */
    suspend fun moreUploads(page: ArtistPage): ArtistPage {
        val (videos, more) = uploads(page.artist.name, YouTubeArtists.moreRequest(page.more ?: return page))
        return page.copy(videos = onlyVideos(page.videos + videos, page.songs), more = more)
    }

    private suspend fun uploads(name: String, request: String): Pair<List<Track>, String?> {
        val body = ask(YouTubeArtists.BROWSE, request)
        // On a channel's own page the views stand where the channel's name is elsewhere.
        return YouTubeArtists.parseVideos(body).map { it.asUpload(name) } to YouTubeArtists.parseMore(body)
    }

    /** Artists that listeners of [seeds] also like, without those in [known] (normalised names). */
    suspend fun newArtists(seeds: List<String>, known: Set<String>): List<Artist> = cached("na:$seeds", 6 * 60) {
        val lists = coroutineScope {
            seeds.map { seed -> async { try {
                val found = YouTubeArtists.parseArtists(ask(YouTubeArtists.SEARCH, YouTubeArtists.artistsRequest(seed))).firstOrNull { sameName(seed, it.name) }
                found?.let { YouTubeArtists.parsePage(ask(YouTubeArtists.BROWSE, YouTubeArtists.pageRequest(it.id)), it.id).similar }.orEmpty()
            } catch (_: IOException) { emptyList() } } }.awaitAll()
        }
        // One from each in turn, so no single favourite fills the shelf.
        (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { i -> lists.mapNotNull { it.getOrNull(i) } }.filter { normalise(it.name) !in known }.distinctBy { it.id }.take(20)
            .ifEmpty { throw IOException("No similar artists") }
    }

    /** The newest songs from [channels], a few from each in turn. */
    suspend fun freshFrom(channels: List<Artist>): List<Track> = cached("ff:${channels.map { it.id }}", 3 * 60) {
        val lists = coroutineScope { channels.map { c -> async { try { uploads(c.name, YouTubeArtists.uploadsRequest(c.id)).first } catch (_: IOException) { emptyList() } } }.awaitAll() }
        // Hour-long mixes are not new songs.
        blend(lists.map { l -> l.filter { it.duration in 60.0..600.0 }.take(6) }, emptyList(), limit = 24).ifEmpty { throw IOException("No new songs") }
    }

    // Free full songs.
    suspend fun freeSearch(term: String): List<Track> = cached("a:$term", 30) {
        Audius.parse(Http.text("${Audius.BASE}/tracks/search?limit=40&query=${Http.enc(term)}"))
    }

    suspend fun freeTrending(genre: String?): List<Track> = cached("t:$genre", 30) {
        Audius.parse(Http.text("${Audius.BASE}/tracks/trending?limit=40&time=week" + (genre?.let { "&genre=${Http.enc(it)}" } ?: "")))
    }

    /** Audius songs whose artist allows downloads. Its own filter lets others through, so the answer is filtered again. */
    suspend fun freeToKeep(term: String?, genre: String?): List<Track> = cached("k:$term:$genre", 30) {
        val what = if (term != null) "&query=${Http.enc(term)}" else "&sort_method=popular" + (genre?.let { "&genre=${Http.enc(it)}" } ?: "")
        Audius.parse(Http.text("${Audius.BASE}/tracks/search?limit=100&has_downloads=true$what")).filter { it.downloadable }.distinctBy { it.id }
    }

    /** Songs that may be kept, from the Internet Archive. [subject] is one of its tags. */
    suspend fun archive(term: String?, subject: String?): List<Track> = cached("ia:$term:$subject", 60) {
        val sort = if (term == null) "&sort[]=week+desc" else ""
        val ids = Archive.parseSearch(Http.text("${Archive.BASE}/advancedsearch.php?output=json&rows=12&fl[]=identifier$sort&q=${Http.enc(Archive.query(term, subject))}"))
        // The search knows albums, the songs are in each album's own description. One bad album must not hide the rest.
        val albums = coroutineScope {
            ids.map { id -> async { runCatching { Archive.parseItem(Http.text("${Archive.BASE}/metadata/${Http.enc(id)}")) } } }.awaitAll()
        }
        if (albums.isNotEmpty() && albums.all { it.isFailure }) throw albums.first().exceptionOrNull() as? IOException ?: IOException("The Internet Archive did not answer")
        Archive.mix(albums.map { it.getOrDefault(emptyList()) }, term)
    }

    /**
     * Videos for a song, best match first. A key allows about a hundred searches a day, so bulk
     * work sets [spareKey] and leaves them for playing.
     */
    suspend fun videos(song: SongName, duration: Double?, limit: Int = YouTube.MAX_CANDIDATES, spareKey: Boolean = false): List<VideoCandidate> {
        val query = "${song.artist} ${song.title}".trim()
        val found = cached("y:$query", 6 * 60) {
            val key = youtubeKey()
            val list = if (key.isNotBlank() && !spareKey) byApi(query, key) else YouTube.parseSearchPage(
                Http.text(
                    "https://www.youtube.com/results?hl=en&search_query=${Http.enc(query)}",
                    mapOf("User-Agent" to Http.DESKTOP, "Accept-Language" to "en-US,en;q=0.9", "Cookie" to "SOCS=CAI"),
                ),
            )
            list.ifEmpty { throw NoVideosException() }
        }
        return rankCandidates(found, song, duration).take(limit)
    }

    /** The same song on YouTube Music, with album art. Empty when it has none. */
    suspend fun songs(song: SongName, duration: Double?): List<VideoCandidate> {
        return rankCandidates(musicSongs("${song.artist} ${song.title}".trim()), song, duration)
    }

    private suspend fun musicSongs(query: String): List<VideoCandidate> =
        cached("m:$query", 6 * 60) { YouTubeMusic.parse(Http.text(YouTubeMusic.URL, mapOf("User-Agent" to Http.DESKTOP), json = YouTubeMusic.request(query))) }

    /** YouTube Music's videos of a song. An official one has lyrics timed to itself, intro and all. */
    suspend fun musicVideos(song: SongName): List<VideoCandidate> {
        val query = "${song.artist} ${song.title}".trim()
        return cached("v:$query", 6 * 60) { YouTubeMusic.parse(Http.text(YouTubeMusic.URL, mapOf("User-Agent" to Http.DESKTOP), json = YouTubeMusic.request(query, videos = true))) }
    }

    private suspend fun byApi(query: String, key: String): List<VideoCandidate> {
        val api = "https://www.googleapis.com/youtube/v3"
        val ids = YouTube.parseApiSearch(Http.text("$api/search?part=id&type=video&videoEmbeddable=true&maxResults=12&q=${Http.enc(query)}&key=${Http.enc(key)}"))
        if (ids.isEmpty()) return emptyList()
        return YouTube.parseApiVideos(Http.text("$api/videos?part=snippet,contentDetails&id=${ids.joinToString(",")}&key=${Http.enc(key)}"))
    }

    suspend fun lookup(videoId: String): Lookup = try {
        val (title, channel) = YouTube.parseOEmbed(Http.text("https://www.youtube.com/oembed?format=json&url=${Http.enc("https://www.youtube.com/watch?v=$videoId")}"))
            ?: return Lookup.Failed(0, "YouTube sent an answer Lucy could not read")
        Lookup.Found(title, channel)
    } catch (e: HttpException) {
        Lookup.Failed(e.status, if (e.status == 401 || e.status == 403) "Private, or embedding is off" else "Video is gone")
    } catch (e: IOException) {
        Lookup.Failed(0, "No connection to YouTube")
    }
}
