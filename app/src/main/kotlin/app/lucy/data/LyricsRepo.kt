package app.lucy.data

import app.lucy.core.Lyrics
import app.lucy.core.SAVED
import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.core.dsp.DemoSynth
import app.lucy.core.parseLrc
import app.lucy.core.isUrdu
import app.lucy.core.parseSavedLrc
import app.lucy.core.readable
import app.lucy.core.toLrc
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/** Looks in the .lrc or embedded text saved at import, then on disk from last time, then online. */
class LyricsRepo(
    private val folder: File, private val search: LyricsSearch,
    /** Called when a song's lyrics make way for ones with other times, so that an old correction does not spoil them. */
    private val retimed: (String) -> Unit = {},
) {
    private val memory = ConcurrentHashMap<String, Lyrics>()
    /** Songs for which not every service answered. */
    private val unsure = ConcurrentHashMap.newKeySet<String>()
    private val turns = ConcurrentHashMap<String, Mutex>()

    /** Null means there are none. Throws when offline, so the caller can offer a retry. */
    suspend fun find(track: Track): Lyrics? = withContext(Dispatchers.IO) {
        // The player, the lock screen and the background search may all want the same song at once.
        turns.getOrPut(track.id) { Mutex() }.withLock { memory[track.id] ?: fresh(track).lyrics }
    }

    /** Like [find], but asks again when a service was silent last time, and says whether that is so now. */
    suspend fun look(track: Track): LyricsSearch.Result = withContext(Dispatchers.IO) {
        turns.getOrPut(track.id) { Mutex() }.withLock { memory[track.id]?.takeIf { track.id !in unsure }?.let { LyricsSearch.Result(it, true) } ?: fresh(track) }
    }

    private val videos = ConcurrentHashMap<String, Lyrics>()

    /**
     * Lyrics for [track] while it plays as a YouTube video that lasts [length] seconds. The song's own times only
     * serve for an upload of the same length; any other result says how long its recording was, so it can be lined up.
     */
    suspend fun forVideo(track: Track, videoId: String, length: Double): Lyrics? = withContext(Dispatchers.IO) {
        videos[videoId]?.let { return@withContext it }
        val own = try { search.ofVideo(videoId, length) } catch (_: IOException) { null } catch (_: IllegalArgumentException) { null }
        // Made for this very video, whatever length anybody gives for it.
        if (own?.synced == true) return@withContext own.copy(duration = null).readable().also { videos[videoId] = it }
        val song = if (length <= 0 || abs(track.duration - length) <= 1) find(track) else search.find(track.copy(duration = length)).lyrics?.readable()
        song ?: own?.readable()
    }

    private suspend fun fresh(track: Track): LyricsSearch.Result {
        val r = load(track)
        val lyrics = r.lyrics?.readable()?.also { memory[track.id] = it }
        if (r.complete) unsure -= track.id else unsure += track.id
        return LyricsSearch.Result(lyrics, r.complete)
    }

    private suspend fun load(track: Track): LyricsSearch.Result {
        fun known(lyrics: Lyrics?, complete: Boolean = true) = LyricsSearch.Result(lyrics, complete)
        if (track.kind == TrackKind.DEMO) return known(DemoSynth.lyrics(track.id))
        val file = File(folder, "${track.id}.lrc")
        val text = if (file.exists()) file.readText() else null
        val saved = text?.let(::parseSavedLrc)
        // Before 1.9 Lucy did not know that videos have lyrics of their own, and until 1.13 she often missed them.
        val doubtful = saved?.duration != null && track.duration > 0 && abs(saved.duration!! - track.duration) > 1 && STAMP !in text!!
        // The words are only turned into other letters for showing, so this looks at how they came.
        val urdu = saved != null && saved.source != SAVED && saved.isUrdu && STAMP !in text!!
        // Before 1.6 Lucy only knew one source and kept bare words when their times were in doubt. Those deserve another look.
        if (saved != null && !doubtful && !urdu && (saved.synced || saved.source != SAVED)) return known(saved)
        val result = try {
            search.find(track)
        } catch (e: IOException) {
            return known(saved ?: throw e, false)
        }
        val found = result.lyrics ?: return known(saved)
        // Lyrics that fit are only traded for ones that fit as well and need no change of letters.
        val better = found.synced && !found.isUrdu && (track.duration <= 0 || found.duration?.let { abs(it - track.duration) <= 2 } == true)
        if (urdu && !doubtful && saved!!.synced && !better) {
            if (result.complete) save(track.id, STAMP + "\n" + text)
            return known(saved, result.complete)
        }
        // Never trade times for bare words.
        if (saved?.synced == true && !found.synced) return known(saved, result.complete)
        if (saved?.synced == true && saved.duration != found.duration) retimed(track.id)
        // Bare words from half a search are shown, but not kept.
        if (found.synced || result.complete) save(track.id, STAMP + "\n" + found.toLrc())
        return known(found, found.synced || result.complete)
    }

    private fun save(id: String, text: String) = try {
        File(folder, "$id.lrc").writeText(text)
    } catch (_: IOException) {
    }

    private companion object {
        const val STAMP = "[lucysearch:3]"
    }

    fun import(id: String, text: String): Boolean {
        val lyrics = parseLrc(text, SAVED) ?: return false
        File(folder, "$id.lrc").writeText(text)
        memory[id] = lyrics.readable()
        return true
    }
}
