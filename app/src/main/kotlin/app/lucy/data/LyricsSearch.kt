package app.lucy.data

import app.lucy.core.Lyrics
import app.lucy.core.SongName
import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.core.VideoCandidate
import app.lucy.core.cleanTitle
import app.lucy.core.coverName
import app.lucy.core.cutsOf
import app.lucy.core.findSong
import app.lucy.core.isUrdu
import app.lucy.core.net.LrcLib
import app.lucy.core.net.YouTubeMusic
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Looks for lyrics whose times fit a song. YouTube Music comes first, because it also recognises files with
 * messy or swapped names. LRCLIB is asked when that has no times, or only times for a recording of another length.
 *
 * @param songs YouTube Music's song search
 * @param videos its video search, for files made from a music video
 * @param get fetches an address; a second argument is JSON to post to it
 */
class LyricsSearch(
    private val songs: suspend (SongName) -> List<VideoCandidate>,
    private val videos: suspend (SongName) -> List<VideoCandidate>,
    private val get: suspend (String, String?) -> String,
    /** Remembers the visitor between runs. */
    private val visitorFile: File? = null,
) {
    @Volatile private var visitor: String? = visitorFile?.takeIf { it.exists() }?.readText()?.ifBlank { null }
    private val hunt = Mutex()
    private var hunts = 0
    private var bare = 0

    /** @property complete false when a service did not answer, so a later try may do better */
    class Result(val lyrics: Lyrics?, val complete: Boolean)

    /** Throws when nothing was found and a service did not answer. */
    suspend fun find(track: Track): Result {
        val options = ArrayList<Lyrics>()
        var trouble: IOException? = null
        suspend fun <T> attempt(load: suspend () -> T?): T? = try {
            load()
        } catch (e: IOException) {
            trouble = e
            null
        } catch (e: IllegalArgumentException) {
            // Not the JSON it used to be.
            trouble = IOException(e)
            null
        }
        fun off(l: Lyrics) = l.duration?.takeIf { track.duration > 0 }?.let { abs(it - track.duration) } ?: 0.0
        // Urdu letters can be turned into Hindi ones, but a version that was written in those reads better.
        fun fits() = options.any { it.synced && off(it) <= CLOSE && !it.isUrdu }

        val seen = LinkedHashMap<String, VideoCandidate>()
        val song = attempt { findSong(track) { name -> songs(name).onEach { seen.putIfAbsent(it.videoId, it) } } }
        if (song != null) {
            fun cuts() = cutsOf(song, seen.values, track.duration)
            if (track.duration > 0 && abs(cuts()[0].duration - track.duration) > CLOSE) attempt { videos(names(track, song)[0]) }?.forEach { seen.putIfAbsent(it.videoId, it) }
            for (cut in cuts().take(4)) {
                attempt { youTube(cut) }?.let(options::add)
                if (fits()) break
            }
        }
        if (!fits()) for (name in names(track, song)) {
            attempt { lrcLib(name, track) }?.let(options::add)
            if (fits()) break
        }
        val best = options.minWithOrNull(compareBy({ !it.synced }, { off(it) > 2 }, { it.isUrdu }, ::off))
        trouble?.let { if (best == null) throw it }
        return Result(best, trouble == null)
    }

    /**
     * The lyrics of one particular video, timed to that video. An official one often starts with a scene or an
     * intro, twenty seconds and more, and the song's own times would run ahead of it by just as much.
     */
    suspend fun ofVideo(videoId: String, length: Double): Lyrics? = youTube(VideoCandidate(videoId, "", "", length.toInt()), waiting = true)

    /** @param waiting somebody is listening right now, so a hunt may ask several at once and need not queue */
    private suspend fun youTube(song: VideoCandidate, waiting: Boolean = false): Lyrics? {
        val page = YouTubeMusic.parseLyricsPage(get(YouTubeMusic.NEXT, YouTubeMusic.songRequest(song.videoId))) ?: return null
        suspend fun ask(visitor: String?) = get(YouTubeMusic.BROWSE, YouTubeMusic.lyricsRequest(page, visitor))
        fun read(body: String) = YouTubeMusic.parseLyrics(body, song.duration.toDouble())
        val first = read(ask(visitor)) ?: return null
        if (first.synced) { bare = 0; return first }
        if (visitor != null) {
            // Many in a row without times: this visitor may have lost them.
            if (++bare >= 10) remember(null)
            return first
        }
        if (waiting) return eagerHunt(::read) { ask(null) } ?: first
        // Only some visitors, about one in twelve, are given the times of music videos. Try a few, and stay the one that gets them.
        // Songs are looked up a few at once, but one hunt serves them all.
        hunt.withLock {
            if (visitor != null) return read(ask(visitor)) ?: first
            if (hunts++ >= MAX_HUNTS) return first
            repeat(TRIES) {
                val body = ask(null)
                read(body)?.takeIf { it.synced }?.let { found -> remember(YouTubeMusic.parseVisitor(body)); return found }
            }
        }
        return first
    }

    private suspend fun eagerHunt(read: (String) -> Lyrics?, ask: suspend () -> String): Lyrics? {
        repeat(EAGER_ROUNDS) {
            val bodies = coroutineScope { List(EAGER_AT_ONCE) { async { try { ask() } catch (_: IOException) { null } } }.awaitAll() }
            if (bodies.all { it == null }) return null
            for (body in bodies) if (body != null) read(body)?.takeIf { it.synced }?.let { remember(YouTubeMusic.parseVisitor(body)); return it }
        }
        return null
    }

    private fun remember(name: String?) {
        visitor = name
        bare = 0
        try { visitorFile?.writeText(name.orEmpty()) } catch (_: IOException) {}
    }

    private fun names(track: Track, song: VideoCandidate?): List<SongName> = listOfNotNull(
        song?.let { SongName(it.channel.split(Regex(" & |, "))[0].trim(), it.title) },
        // A file whose name says nothing would only bring up somebody else's song.
        if (track.kind == TrackKind.LOCAL) coverName(track)?.takeIf { it.artist.isNotEmpty() } else SongName(track.artist, cleanTitle(track.title)),
    ).distinctBy { "${it.artist}|${it.title}".lowercase() }

    private suspend fun lrcLib(name: SongName, track: Track): Lyrics? {
        val song = "track_name=${Http.enc(name.title)}&artist_name=${Http.enc(name.artist)}"
        // The exact lookup matches the recording's length within two seconds.
        if (track.duration > 0) {
            try {
                val album = if (track.album.isNotEmpty() && track.kind != TrackKind.LOCAL) "&album_name=${Http.enc(track.album)}" else ""
                LrcLib.parseOne(get("$LRCLIB/get?$song$album&duration=${track.duration.roundToInt()}", null))?.let { if (it.synced && !it.isUrdu) return it }
            } catch (e: HttpException) {
                if (e.status != 404 && e.status != 400) throw e
            }
        }
        return LrcLib.parseSearch(get("$LRCLIB/search?$song", null), track.duration)
    }

    private companion object {
        const val LRCLIB = "https://lrclib.net/api"
        /** Seconds two recordings may differ and still be the same one. */
        const val CLOSE = 1.0
        const val MAX_HUNTS = 3
        const val TRIES = 12
        const val EAGER_ROUNDS = 8
        const val EAGER_AT_ONCE = 4
    }
}
