package app.lucy

import app.lucy.audio.byteRange
import app.lucy.core.Playlist
import app.lucy.core.SmartPlaylist
import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.core.isFull
import app.lucy.core.isMissing
import app.lucy.data.LibraryData
import app.lucy.data.Pin
import app.lucy.data.PinKind
import app.lucy.data.SavedQueue
import app.lucy.data.SavedQueues
import app.lucy.data.Settings
import app.lucy.data.Translator
import app.lucy.data.joined
import app.lucy.data.portable
import app.lucy.data.relinked
import app.lucy.data.restored
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BackupTest {
    private fun song(id: String) = Track(id, TrackKind.LOCAL, "Title $id", "Artist", duration = 180.0, uri = "content://old/$id", addedAt = 5)
    private val stream = Track("s", TrackKind.REMOTE, "Free", "Someone", streamUrl = "https://x/y")
    private val old = LibraryData(
        listOf(song("a").copy(liked = true, title = "By hand", namesByHand = true), song("b"), stream), listOf(Playlist("p", "Road", listOf("a", "s"), 1)),
        smart = listOf(SmartPlaylist("m", "Loved", liked = true)), pins = listOf(Pin(PinKind.PLAYLIST, "p")),
    )

    @Test fun `a new phone gets everything, and files are found again`() {
        val fresh = LibraryData().joined(old)
        assertEquals(old.tracks.map { it.id }, fresh.tracks.map { it.id })
        assertTrue(fresh.tracks[0].isMissing && !fresh.tracks[0].isFull, "an address from the old phone must not be kept")
        assertTrue(fresh.tracks[2].isFull)
        assertEquals(old.playlists, fresh.playlists)
        assertEquals(old.smart, fresh.smart)
        assertEquals(old.pins, fresh.pins)
        val linked = fresh.relinked(mapOf("a" to "content://new/a"))
        assertEquals("content://new/a", linked.tracks[0].uri)
        assertTrue(linked.tracks[1].isMissing)
    }

    @Test fun `restoring adds and never takes away`() {
        val here = LibraryData(listOf(song("b").copy(uri = "content://new/b", liked = true), song("c")), listOf(Playlist("p", "Road trip", listOf("c"), 1), Playlist("q", "Mine", listOf("c"), 2)), forgotten = setOf("a", "z"))
        val d = here.joined(old)
        assertEquals(setOf("a", "b", "c", "s"), d.tracks.map { it.id }.toSet())
        val b = d.tracks.first { it.id == "b" }
        assertEquals("content://new/b", b.uri)
        assertTrue(b.liked)
        assertEquals(listOf("a", "s", "c"), d.playlists.first { it.id == "p" }.trackIds)
        assertEquals("Road trip", d.playlists.first { it.id == "p" }.name)
        assertTrue(d.playlists.any { it.id == "q" })
        assertEquals(setOf("z"), d.forgotten)
        assertEquals(d, d.joined(old), "a second time changes nothing")
    }

    @Test fun `the YouTube key stays where it is`() {
        val s = Settings(youtubeKey = "mine", nudges = mapOf("a" to 1)).restored(Settings(youtubeKey = "", speed = 1.5f, nudges = mapOf("b" to 2)))
        assertEquals("mine", s.youtubeKey)
        assertEquals(1.5f, s.speed)
        assertEquals(mapOf("a" to 1, "b" to 2), s.nudges)
        assertNull(old.portable().tracks[0].uri)
    }

    private fun queue(id: String, vararg songs: String, kept: Boolean = false) = SavedQueue(id, songs.toList(), 0, 0.0, 0, kept)

    @Test fun `earlier queues are kept, the oldest go first`() {
        var q = SavedQueues().with(queue("0", "x", "y", kept = true))
        for (i in 1..20) q = q.with(queue("$i", "a$i", "b"))
        assertEquals(13, q.list.size)
        assertTrue(q.list.any { it.id == "0" }, "a pinned queue stays")
        assertEquals("20", q.list[0].id)
        q = q.with(queue("again", "y", "x"))
        assertEquals(13, q.list.size)
        assertTrue(q.list[0].kept, "the same songs again keep their pin")
    }

    @Test fun `the TV may ask for a part of a song`() {
        assertEquals(0L to 99L, byteRange(null, 100))
        assertEquals(10L to 99L, byteRange("bytes=10-", 100))
        assertEquals(10L to 20L, byteRange("bytes=10-20", 100))
        assertEquals(90L to 99L, byteRange("bytes=-10", 100))
        assertEquals(50L to 99L, byteRange("bytes=50-500", 100))
        assertNull(byteRange("bytes=100-", 100))
    }

    private fun answer(text: String) = text.split("\n").let { l -> "[[" + l.mapIndexed { i, s -> "[\"$s${if (i < l.lastIndex) "\\n" else ""}\",\"\",null]" }.joinToString(",") + "],null,\"hi\"]" }

    @Test fun `each line gets its own translation, and is asked for once`() = runBlocking {
        var asked = 0
        val folder = Files.createTempDirectory("t").toFile()
        // This Google loses a line break whenever it gets more than two lines.
        val t = Translator(folder) { _, f -> asked++; val l = f.getValue("q").split("\n"); assertEquals("en", f["tl"]); answer(if (l.size > 2) l.joinToString(" ") else l.joinToString("\n") { "<$it>" }) }
        val lines = listOf("ek", "do", "", "♪", "teen", "ek", "char")
        val out = t.translate("x", lines, "en")
        assertEquals(mapOf("ek" to "<ek>", "do" to "<do>", "teen" to "<teen>", "char" to "<char>"), out)
        val before = asked
        assertEquals(out, t.translate("x", lines, "en"))
        assertEquals(before, asked)
        assertFalse(t.translate("x", listOf("ek"), "xx").isNotEmpty())
        assertFailsWith<java.io.IOException> { Translator.parse("<html>sorry</html>") }
        folder.deleteRecursively()
        Unit
    }
}
