package app.lucy.data

import app.lucy.core.Track
import app.lucy.core.TrackKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

enum class LyricsPhase { IDLE, LOOKING, AFTER_COVERS, NEEDS_WIFI, OFFLINE, TROUBLE, OFF }
data class LyricsStatus(val phase: LyricsPhase = LyricsPhase.IDLE, val left: Int = 0)

/** Raise this when the search gets better, and every song that did not bring its own lyrics is checked once more. */
private const val SEARCH = 2

/** A song whose audio is on this phone, so its lyrics should be too. */
private val Track.isKept get() = kind != TrackKind.DEMO && uri != null
val Track.lacksLyrics get() = isKept && !hasLyrics && lyricSearch >= SEARCH
internal val Track.wantsLyrics get() = isKept && lyricSearch < SEARCH && (!hasLyrics || lyricSearch > 0)

/** Fetches lyrics for the songs on the phone ahead of time, one by one, so that they also follow along offline. */
class LyricsFinder(private val library: Library, private val lyrics: LyricsRepo, settings: JsonStore<Settings>, covers: CoverFinder, importer: Importer, scope: CoroutineScope) {
    private data class Session(val failures: Int = 0, val skipped: Set<String> = emptySet())

    private val session = MutableStateFlow(Session())
    private val flow = MutableStateFlow(LyricsStatus())
    val status: StateFlow<LyricsStatus> = flow

    init {
        val busy = combine(covers.status, importer.progress) { c, i -> c.phase == CoverPhase.LOOKING || i?.running == true }
        val turns = combine(library.store.state, settings.state, covers.net, session, busy) { data, s, net, session, busy ->
            val todo = data.tracks.filter { it.wantsLyrics && it.id !in session.skipped }
            val phase = when {
                !s.autoLyrics -> LyricsPhase.OFF
                todo.isEmpty() -> LyricsPhase.IDLE
                net == Net.NONE -> LyricsPhase.OFFLINE
                net == Net.METERED && !s.coversOnMobile -> LyricsPhase.NEEDS_WIFI
                // Both ask YouTube, so they take turns.
                busy -> LyricsPhase.AFTER_COVERS
                session.failures >= MAX_FAILURES -> LyricsPhase.TROUBLE
                else -> LyricsPhase.LOOKING
            }
            flow.value = LyricsStatus(phase, todo.size)
            todo.firstOrNull()?.takeIf { phase == LyricsPhase.LOOKING }
        }
        scope.launch(Dispatchers.IO) {
            while (true) {
                val track = turns.first { it != null }!!
                try {
                    val found = lyrics.find(track)
                    session.update { it.copy(failures = 0) }
                    library.change(track.id) { it.copy(hasLyrics = found?.synced == true, lyricSearch = SEARCH) }
                } catch (_: IOException) {
                    // This song waits until next time. One bad answer must not hold up the others.
                    session.update { it.copy(failures = it.failures + 1, skipped = it.skipped + track.id) }
                }
                delay(PAUSE_MS)
            }
        }
        scope.launch {
            while (true) {
                flow.first { it.phase == LyricsPhase.TROUBLE }
                delay(RETRY_MS)
                retry()
            }
        }
    }

    fun retry() { session.value = Session() }

    fun lookAgain() {
        retry()
        library.store.update { d -> d.copy(tracks = d.tracks.map { if (it.lacksLyrics) it.copy(lyricSearch = 0) else it }) }
    }

    private companion object {
        const val MAX_FAILURES = 3
        const val PAUSE_MS = 1_500L
        const val RETRY_MS = 5 * 60_000L
    }
}
