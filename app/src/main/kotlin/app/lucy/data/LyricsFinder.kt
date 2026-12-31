package app.lucy.data

import app.lucy.core.Track
import app.lucy.core.TrackKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import kotlin.math.min

enum class LyricsPhase { IDLE, LOOKING, AFTER_COVERS, NEEDS_WIFI, OFFLINE, TROUBLE, OFF }
data class LyricsStatus(val phase: LyricsPhase = LyricsPhase.IDLE, val left: Int = 0)

/** Raise this when the search gets better, and every song that did not bring its own lyrics is checked once more. */
private const val SEARCH = 2

/** A song whose audio is on this phone, so its lyrics should be too. */
private val Track.isKept get() = kind != TrackKind.DEMO && uri != null
val Track.lacksLyrics get() = isKept && !hasLyrics && lyricSearch >= SEARCH
internal val Track.wantsLyrics get() = isKept && lyricSearch < SEARCH && (!hasLyrics || lyricSearch > 0)

/** How the search went since Lucy started. */
internal data class LyricsRun(val failures: Int = 0, val skipped: Set<String> = emptySet(), val tries: Map<String, Int> = emptyMap(), val late: Set<String> = emptySet()) {
    /** This song waits until next time. One bad answer must not hold up the others. */
    fun missed(id: String) = copy(skipped = skipped + id, tries = tries + (id to (tries[id] ?: 0) + 1))
}

/** What the finder is up to, and the songs whose turn it is if it may look now. */
internal fun nextLyrics(tracks: List<Track>, s: Settings, net: Net, run: LyricsRun, covering: Boolean, importing: Boolean, refused: Boolean = false, atOnce: Int = AT_ONCE): Pair<LyricsStatus, List<Track>> {
    val todo = tracks.filter { it.wantsLyrics }
    // Songs that failed go to the back, or a few stubborn ones would keep all others from ever getting a turn.
    val open = todo.filter { it.id !in run.skipped && (run.tries[it.id] ?: 0) < MAX_TRIES }.sortedBy { (run.tries[it.id] ?: 0) + if (it.id in run.late) 1 else 0 }
    // The search for covers also puts names right, and the right name finds the right lyrics. So a song waits for its own cover, not for all.
    val next = if (importing) emptyList() else open.filter { !covering || !it.wantsLook }.take(atOnce)
    val phase = when {
        !s.autoLyrics -> LyricsPhase.OFF
        todo.isEmpty() -> LyricsPhase.IDLE
        net == Net.NONE -> LyricsPhase.OFFLINE
        net == Net.METERED && !s.coversOnMobile -> LyricsPhase.NEEDS_WIFI
        refused || run.failures >= MAX_FAILURES || open.isEmpty() -> LyricsPhase.TROUBLE
        next.isEmpty() -> LyricsPhase.AFTER_COVERS
        else -> LyricsPhase.LOOKING
    }
    return LyricsStatus(phase, todo.size) to if (phase == LyricsPhase.LOOKING) next else emptyList()
}

/** Rounds in a row without any answer before the search takes a break. */
private const val MAX_FAILURES = 3
/** Times one song is tried before it waits for the next start of Lucy. */
private const val MAX_TRIES = 5
private const val AT_ONCE = 3

/** Fetches lyrics for the songs on the phone ahead of time, a few at once, so that they are there before a song is played and also follow along offline. */
class LyricsFinder(private val library: Library, private val lyrics: LyricsRepo, settings: JsonStore<Settings>, covers: CoverFinder, importer: Importer, scope: CoroutineScope) {
    private val session = MutableStateFlow(LyricsRun())
    private val flow = MutableStateFlow(LyricsStatus())
    val status: StateFlow<LyricsStatus> = flow

    init {
        val others = combine(covers.status, importer.progress, Http.youtube.waiting) { c, i, r -> Triple(c.phase == CoverPhase.LOOKING, i?.running == true, r != null) }
        val turns = combine(library.store.state, settings.state, covers.net, session, others) { data, s, net, run, (covering, importing, refused) ->
            val (status, next) = nextLyrics(data.tracks, s, net, run, covering, importing, refused, if (Http.youtube.careful) 1 else AT_ONCE)
            flow.value = status
            next
        }
        scope.launch(Dispatchers.IO + Patient) {
            while (true) {
                val batch = turns.first { it.isNotEmpty() }
                val answered = coroutineScope { batch.map { async { look(it) } }.awaitAll() }.filterNotNull()
                if (answered.isEmpty()) continue
                session.update { it.copy(failures = if (answered.any { ok -> ok }) 0 else it.failures + 1) }
                delay(PAUSE_MS)
            }
        }
        // Songs that failed because the connection went away get their turn as soon as there is one again.
        scope.launch { covers.net.collect { if (it != Net.NONE) retry() } }
        scope.launch {
            var wait = RETRY_MS
            flow.map { it.phase }.distinctUntilChanged().collectLatest { phase ->
                if (phase != LyricsPhase.TROUBLE) return@collectLatest
                delay(wait)
                wait = min(wait * 2, 8 * RETRY_MS)
                retry()
            }
        }
    }

    /** False when nobody answered, null when YouTube wants to be left alone. That is not counted against the song. */
    private suspend fun look(track: Track): Boolean? {
        try {
            val result = lyrics.look(track)
            library.change(track.id) { it.copy(hasLyrics = result.lyrics?.synced == true, lyricSearch = if (result.complete) SEARCH else it.lyricSearch) }
            // Half an answer is good for now, but the song is asked about again.
            if (!result.complete) { if (refused(track)) return null else session.update { it.missed(track.id) } }
        } catch (_: IOException) {
            if (refused(track)) return null
            session.update { it.missed(track.id) }
            return false
        }
        return true
    }

    private suspend fun refused(track: Track) = (Http.youtube.waiting.first() != null).also { if (it) session.update { run -> run.copy(late = run.late + track.id) } }

    /** Another chance for the songs that failed, up to a point. */
    fun retry() = session.update { it.copy(failures = 0, skipped = emptySet()) }

    /** The same at the user's wish, so without a limit. */
    fun resume() {
        Http.youtube.tryNow()
        session.value = LyricsRun()
    }

    fun lookAgain() {
        resume()
        library.store.update { d -> d.copy(tracks = d.tracks.map { if (it.lacksLyrics) it.copy(lyricSearch = 0) else it }) }
    }

    private companion object {
        const val PAUSE_MS = 600L
        const val RETRY_MS = 5 * 60_000L
    }
}
