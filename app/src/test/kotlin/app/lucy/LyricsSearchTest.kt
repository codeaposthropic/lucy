package app.lucy

import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.core.VideoCandidate
import app.lucy.data.HttpException
import app.lucy.data.LyricsRepo
import app.lucy.data.LyricsSearch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LyricsSearchTest {
    private val file = Track("f", TrackKind.LOCAL, "Banjaare (Official Video)", "Banjaara Mai Tera", duration = 178.0)
    private val song = VideoCandidate("song", "Banjaara Mai Tera", "Banjaare & Roni", 178)
    private val timed = """{"timedLyricsData":[{"lyricLine":"From YouTube","cueRange":{"startTimeMilliseconds":"1000","endTimeMilliseconds":"2000"}}]}"""
    private val bare = """{"timedLyricsData":[{"lyricLine":"From YouTube"}]}"""
    private val calls = ArrayList<String>()

    private fun search(found: List<VideoCandidate> = listOf(song), lyrics: String? = timed, lrclib: (String) -> String = { throw HttpException(404) }) =
        LyricsSearch({ found }) { url, json ->
            calls += url
            when {
                "/next" in url -> if (lyrics == null) "{}" else """{"browseEndpoint":{"browseId":"MPLYt_1"}}"""
                "/browse" in url -> { assertTrue("MPLYt_1" in json!!); lyrics!! }
                "/search" in url && lrclib("") == "none" -> "[]"
                else -> lrclib(url).let { if (it == "none") throw HttpException(404) else it }
            }
        }

    @Test fun `a swapped name still gets its lyrics`() = runBlocking {
        val r = search().find(file)
        assertEquals("From YouTube", r.lyrics!!.lines[0].text); assertTrue(r.lyrics!!.synced && r.complete)
        assertTrue(calls.none { "lrclib" in it })
    }

    @Test fun `asks LRCLIB by the right name when YouTube has no times`() = runBlocking {
        val r = search(lyrics = bare) { """{"duration":178,"syncedLyrics":"[00:01.00]From LRCLIB"}""" }.find(file)
        assertEquals("From LRCLIB", r.lyrics!!.lines[0].text)
        assertTrue("track_name=Banjaara+Mai+Tera&artist_name=Banjaare&" in calls.last(), calls.last())
    }

    @Test fun `times for another length lose to times that fit but beat bare words`() = runBlocking {
        val long = listOf(song.copy(duration = 200))
        assertEquals("From LRCLIB", search(long) { """{"duration":178,"syncedLyrics":"[00:01.00]From LRCLIB"}""" }.find(file).lyrics!!.lines[0].text)
        val r = search(long) { "none" }.find(file)
        assertTrue(r.lyrics!!.synced); assertEquals(200.0, r.lyrics!!.duration)
    }

    @Test fun `tells no lyrics from no answer`() = runBlocking {
        assertNull(search(lyrics = null) { "none" }.find(file).lyrics)
        assertFailsWith<IOException> { search(lyrics = "<html>") { throw IOException("offline") }.find(file) }
        val half = search(lyrics = bare) { throw IOException("offline") }.find(file)
        assertEquals(false, half.lyrics!!.synced); assertEquals(false, half.complete)
    }

    @Test fun `keeps lyrics for offline and replaces old bare words`() = runBlocking {
        val folder = Files.createTempDirectory("lyrics").toFile()
        val offline = LyricsSearch({ throw IOException("offline") }) { _, _ -> throw IOException("offline") }
        File(folder, "f.lrc").writeText("Old words")
        assertEquals("Old words", LyricsRepo(folder, offline).find(file)!!.lines[0].text)
        assertTrue(LyricsRepo(folder, search()).find(file)!!.synced)
        assertEquals("From YouTube", LyricsRepo(folder, offline).find(file)!!.lines[0].text)
        folder.deleteRecursively(); Unit
    }
}
