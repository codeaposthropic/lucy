package app.lucy.data

import app.lucy.core.Lyrics
import app.lucy.core.SAVED
import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.core.dsp.DemoSynth
import app.lucy.core.parseLrc
import app.lucy.core.parseSavedLrc
import app.lucy.core.toLrc
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Looks in the .lrc or embedded text saved at import, then on disk from last time, then online. */
class LyricsRepo(private val folder: File, private val search: LyricsSearch) {
    private val memory = ConcurrentHashMap<String, Lyrics>()
    private val turns = ConcurrentHashMap<String, Mutex>()

    /** Null means there are none. Throws when offline, so the caller can offer a retry. */
    suspend fun find(track: Track): Lyrics? = withContext(Dispatchers.IO) {
        // The player, the lock screen and the background search may all want the same song at once.
        turns.getOrPut(track.id) { Mutex() }.withLock { memory[track.id] ?: load(track)?.also { memory[track.id] = it } }
    }

    private suspend fun load(track: Track): Lyrics? {
        if (track.kind == TrackKind.DEMO) return DemoSynth.lyrics(track.id)
        val file = File(folder, "${track.id}.lrc")
        val saved = if (file.exists()) parseSavedLrc(file.readText()) else null
        // Before 1.6 Lucy only knew one source and kept bare words when their times were in doubt. Those deserve another look.
        if (saved != null && (saved.synced || saved.source != SAVED)) return saved
        val result = try {
            search.find(track)
        } catch (e: IOException) {
            return saved ?: throw e
        }
        val found = result.lyrics ?: return saved
        // Bare words from half a search are shown, but not kept.
        if (found.synced || result.complete) save(track.id, found.toLrc())
        return found
    }

    private fun save(id: String, text: String) = try {
        File(folder, "$id.lrc").writeText(text)
    } catch (_: IOException) {
    }

    fun import(id: String, text: String): Boolean {
        val lyrics = parseLrc(text, SAVED) ?: return false
        File(folder, "$id.lrc").writeText(text)
        memory[id] = lyrics
        return true
    }
}
