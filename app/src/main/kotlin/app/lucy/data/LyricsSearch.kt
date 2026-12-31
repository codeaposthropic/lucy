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
import app.lucy.core.net.LrcLib
import app.lucy.core.net.YouTubeMusic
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
) {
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
        fun fits() = options.any { it.synced && off(it) <= CLOSE }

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
        val best = options.minWithOrNull(compareBy({ !it.synced }, ::off))
        trouble?.let { if (best == null) throw it }
        return Result(best, trouble == null)
    }

    private suspend fun youTube(song: VideoCandidate): Lyrics? {
        val page = YouTubeMusic.parseLyricsPage(get(YouTubeMusic.NEXT, YouTubeMusic.songRequest(song.videoId))) ?: return null
        return YouTubeMusic.parseLyrics(get(YouTubeMusic.BROWSE, YouTubeMusic.lyricsRequest(page)), song.duration.toDouble())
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
                LrcLib.parseOne(get("$LRCLIB/get?$song$album&duration=${track.duration.roundToInt()}", null))?.let { if (it.synced) return it }
            } catch (e: HttpException) {
                if (e.status != 404 && e.status != 400) throw e
            }
        }
        return LrcLib.parseSearch(get("$LRCLIB/search?$song", null), track.duration)
    }

    private companion object {
        const val LRCLIB = "https://lrclib.net/api"
        /** Seconds two recordings may differ and still be the same one. */
        const val CLOSE = 1.5
    }
}
