package app.lucy

import app.lucy.core.Duplicate
import app.lucy.core.FileFate
import app.lucy.core.Playlist
import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.data.LibraryData
import app.lucy.data.PICKED
import app.lucy.data.leaving
import app.lucy.data.without
import app.lucy.data.withBack
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DuplicateLibraryTest {
    private fun song(id: String) = Track(id, TrackKind.LOCAL, "Barsaat", "Banjaare", duration = 180.0, uri = "content://x/$id", addedAt = 5)
    private val a = song("a")
    private val b = song("b").copy(liked = true, coverFile = "ytm-1", coverSearch = PICKED + 4, addedAt = 2)
    private val other = song("o")
    private val start = LibraryData(listOf(a, other, b), listOf(Playlist("p", "P", listOf("b", "o"), 0), Playlist("q", "Q", listOf("a", "b"), 0), Playlist("r", "R", listOf("o"), 0)))

    @Test fun `the kept song takes over everything`() {
        val d = start.without(Duplicate(a, b), 9)
        assertEquals(listOf("a", "o"), d.tracks.map { it.id })
        assertEquals(listOf(listOf("a", "o"), listOf("a"), listOf("o")), d.playlists.map { it.trackIds })
        val kept = d.tracks[0]
        assertTrue(kept.liked)
        assertEquals("ytm-1", kept.coverFile)
        assertEquals(PICKED, kept.coverSearch)
        assertEquals(2, kept.addedAt)
        assertEquals(b, d.removed.single().track)
        assertEquals(1, d.leaving.size)
        assertSame(d, d.without(Duplicate(a, b), 10), "a second time changes nothing")
    }

    @Test fun `a removed song comes back for good`() {
        val d = start.without(Duplicate(a, b), 9).withBack("b")
        assertEquals(setOf("a", "o", "b"), d.tracks.map { it.id }.toSet())
        assertEquals(listOf(listOf("a", "b", "o"), listOf("a", "b"), listOf("o")), d.playlists.map { it.trackIds })
        assertEquals(setOf("b"), d.apart)
        assertTrue(d.removed.isEmpty())
    }

    @Test fun `no file leaves without its kept copy in the library`() {
        val d = start.without(Duplicate(a, b), 9)
        assertTrue(d.copy(tracks = d.tracks.filter { it.id != "a" }).leaving.isEmpty())
        assertTrue(d.copy(removed = d.removed.map { it.copy(file = FileFate.KEPT) }).leaving.isEmpty())
        // The kept copy is itself replaced by a better one later.
        val twice = d.without(Duplicate(other, a), 10)
        assertEquals(listOf("o", "o"), twice.removed.map { it.keptId })
        assertEquals(2, twice.leaving.size)
    }
}
