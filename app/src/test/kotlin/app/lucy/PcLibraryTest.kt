package app.lucy

import app.lucy.core.Playlist
import app.lucy.core.RemovedSong
import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.core.pc.PcCommand
import app.lucy.data.LibraryData
import app.lucy.data.after
import app.lucy.data.forPc
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PcLibraryTest {
    private fun song(id: String) = Track(id, TrackKind.LOCAL, "Title $id", "Artist", duration = 180.0, uri = "content://x/$id", coverFile = "$id.img", fromPc = id == "a")
    private val start = LibraryData(listOf(song("a"), song("b")), listOf(Playlist("p", "P", listOf("a"), 5)), removed = listOf(RemovedSong(song("x"), "b", 1)), forgotten = setOf("z"))

    @Test fun `the PC hears what is on the phone`() {
        val d = start.forPc()
        assertEquals(listOf("a", "b"), d.songs.map { it.id })
        assertEquals(listOf(true, false), d.songs.map { it.fromPc })
        assertEquals(mapOf("x" to "b"), d.same)
        assertEquals(listOf("z"), d.gone)
    }

    @Test fun `changes from the PC can be made twice`() {
        val commands = listOf(
            PcCommand("1", "name", "a", title = "Naam", artist = "", album = "Al"), PcCommand("2", "like", "b", on = true),
            // x was a duplicate of b, and y is not on this phone.
            PcCommand("3", "playlist", playlist = "q", name = "Q", songs = listOf("x", "y", "a", "b")), PcCommand("4", "playlist", playlist = "p", name = "New", songs = listOf("b", "a")),
        )
        fun LibraryData.all() = commands.fold(this) { d, c -> d.after(c) }
        val once = start.all()
        assertEquals("Naam" to "Unknown artist", once.tracks[0].let { it.title to it.artist })
        assertTrue(once.tracks[0].namesByHand && once.tracks[1].liked)
        assertEquals(listOf("New" to listOf("b", "a"), "Q" to listOf("b", "a")), once.playlists.map { it.name to it.trackIds })
        assertEquals(5, once.playlists[0].createdAt)
        assertEquals(once.playlists.map { it.trackIds }, once.all().playlists.map { it.trackIds })
        assertEquals(listOf("p"), once.after(PcCommand("5", "dropPlaylist", playlist = "q")).playlists.map { it.id })
    }
}
