package app.lucy.data

import app.lucy.core.Lyrics
import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.core.cleanTitle
import app.lucy.core.dsp.DemoSynth
import app.lucy.core.net.LrcLib
import app.lucy.core.parseLrc
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/** Looks in the .lrc or embedded text saved at import, then on disk from last time, then on LRCLIB. */
class LyricsRepo(private val folder: File) {
    private val memory = ConcurrentHashMap<String, Lyrics>()

    /** Null means there are none. Throws when offline, so the caller can offer a retry. */
    suspend fun find(track: Track): Lyrics? = withContext(Dispatchers.IO) {
        memory[track.id]?.let { return@withContext it }
        val found = when {
            track.kind == TrackKind.DEMO -> DemoSynth.lyrics(track.id)
            else -> {
                val file = File(folder, "${track.id}.lrc")
                if (file.exists()) parseLrc(file.readText(), "Saved") else online(track)?.also { save(track.id, it) }
            }
        }
        found?.also { memory[track.id] = it }
    }

    private suspend fun online(track: Track): Lyrics? {
        val title = cleanTitle(track.title)
        val base = "https://lrclib.net/api"
        // The exact lookup matches the recording's length within two seconds.
        if (track.duration > 0) {
            try {
                val url = "$base/get?track_name=${Http.enc(title)}&artist_name=${Http.enc(track.artist)}" +
                    (if (track.album.isNotEmpty()) "&album_name=${Http.enc(track.album)}" else "") + "&duration=${track.duration.roundToInt()}"
                LrcLib.parseOne(Http.text(url))?.let { if (it.synced) return it }
            } catch (e: HttpException) {
                if (e.status != 404 && e.status != 400) throw e
            }
        }
        val found = LrcLib.parseSearch(Http.text("$base/search?track_name=${Http.enc(title)}&artist_name=${Http.enc(track.artist)}"), track.duration) ?: return null
        // Timing from a very different edit would be wrong all the way through; keep the words only.
        val length = found.duration
        return if (found.synced && track.duration > 0 && length != null && abs(length - track.duration) > 12) found.copy(synced = false) else found
    }

    private fun save(id: String, lyrics: Lyrics) = try {
        File(folder, "$id.lrc").writeText(toLrc(lyrics))
    } catch (_: IOException) {
    }

    fun import(id: String, text: String): Boolean {
        val lyrics = parseLrc(text, "Saved") ?: return false
        File(folder, "$id.lrc").writeText(text)
        memory[id] = lyrics
        return true
    }

    companion object {
        fun toLrc(l: Lyrics) = l.lines.joinToString("\n") {
            if (!l.synced) it.text else "[%02d:%05.2f]%s".format(java.util.Locale.ROOT, (it.time / 60).toInt(), it.time % 60, it.text)
        }
    }
}
