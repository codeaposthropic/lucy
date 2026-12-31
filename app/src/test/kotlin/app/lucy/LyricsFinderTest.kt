package app.lucy

import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.data.LyricsPhase
import app.lucy.data.LyricsRun
import app.lucy.data.Net
import app.lucy.data.Settings
import app.lucy.data.nextLyrics
import org.junit.Test
import kotlin.test.assertEquals

class LyricsFinderTest {
    private fun song(id: String, named: Boolean = true) = Track(id, TrackKind.LOCAL, id, "X", uri = "content://$id", coverSearch = if (named) 999 else 0)
    private val songs = listOf("a", "b", "c", "d", "e").map { song(it) }

    private fun next(tracks: List<Track> = songs, s: Settings = Settings(), net: Net = Net.FREE, run: LyricsRun = LyricsRun(), covering: Boolean = false, importing: Boolean = false) =
        nextLyrics(tracks, s, net, run, covering, importing).let { (status, next) -> status.phase to next.joinToString("") { it.id } }

    @Test fun `goes through all songs on wifi, a few at once`() {
        assertEquals(LyricsPhase.LOOKING to "abc", next())
        assertEquals(LyricsPhase.NEEDS_WIFI to "", next(net = Net.METERED))
        assertEquals(LyricsPhase.OFFLINE to "", next(net = Net.NONE))
        assertEquals(LyricsPhase.OFF to "", next(s = Settings(autoLyrics = false)))
    }

    @Test fun `a song waits for its own name but not for all covers`() {
        assertEquals(LyricsPhase.LOOKING to "b", next(listOf(song("a", named = false), song("b")), covering = true))
        assertEquals(LyricsPhase.AFTER_COVERS to "", next(listOf(song("a", named = false)), covering = true))
        // Without a search for covers the names stay as they are.
        assertEquals(LyricsPhase.LOOKING to "a", next(listOf(song("a", named = false))))
        assertEquals(LyricsPhase.AFTER_COVERS to "", next(importing = true))
    }

    @Test fun `songs that fail do not keep the others waiting`() {
        val failed = LyricsRun().missed("a").missed("b").missed("c")
        assertEquals(LyricsPhase.LOOKING to "de", next(run = failed))
        // On the next round they come last.
        assertEquals(LyricsPhase.LOOKING to "dea", next(run = failed.copy(skipped = emptySet())))
        // Still counted while they wait for another try.
        val (status, _) = nextLyrics(songs.take(3), Settings(), Net.FREE, failed, false, false)
        assertEquals(LyricsPhase.TROUBLE to 3, status.phase to status.left)
    }
}
