package app.lucy

import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.core.VideoCandidate
import app.lucy.core.needsLiningUp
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
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LyricsSearchTest {
    private val file = Track("f", TrackKind.LOCAL, "Banjaare (Official Video)", "Banjaara Mai Tera", duration = 178.0)
    private val song = VideoCandidate("song", "Banjaara Mai Tera", "Banjaare & Roni", 178)
    private val timed = """{"timedLyricsData":[{"lyricLine":"From YouTube","cueRange":{"startTimeMilliseconds":"1000","endTimeMilliseconds":"2000"}}]}"""
    private val bare = """{"timedLyricsData":[{"lyricLine":"From YouTube"}]}"""
    private val calls = ArrayList<String>()

    private fun search(found: List<VideoCandidate> = listOf(song), lyrics: String? = timed, videos: List<VideoCandidate> = emptyList(), lrclib: (String) -> String = { throw HttpException(404) }) =
        LyricsSearch({ found }, { videos }, { url, json ->
            calls += url
            when {
                "/next" in url && "official" in json!! -> """{"browseEndpoint":{"browseId":"MPLYt_video"}}"""
                "/next" in url -> if (lyrics == null) "{}" else """{"browseEndpoint":{"browseId":"MPLYt_1"}}"""
                "/browse" in url && "MPLYt_video" in json!! -> timed.replace("From YouTube", "From the video").replace("1000", "15000").replace("2000", "16000")
                "/browse" in url -> { assertTrue("MPLYt_1" in json!!); lyrics!! }
                "/search" in url && lrclib("") == "none" -> "[]"
                else -> lrclib(url).let { if (it == "none") throw HttpException(404) else it }
            }
        })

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

    @Test fun `a file made from the video gets the times of the video`() = runBlocking {
        val video = VideoCandidate("official", "Banjaare - Banjaara Mai Tera (Official Video)", "Banjaare", 192)
        val r = search(videos = listOf(video)) { "none" }.find(file.copy(duration = 192.4))
        assertEquals("From the video", r.lyrics!!.lines[0].text); assertEquals(192.0, r.lyrics!!.duration)
        // The album version needs no second search.
        assertEquals("From YouTube", search(videos = listOf(video)).find(file).lyrics!!.lines[0].text)
    }

    @Test fun `a video that plays gets its own times, and never those of a shorter song`() = runBlocking {
        val folder = Files.createTempDirectory("lyrics").toFile()
        val remote = file.copy(kind = TrackKind.REMOTE, title = "Banjaara Mai Tera", artist = "Banjaare")
        val own = LyricsRepo(folder, search()).forVideo(remote, "official", 200.0)!!
        assertEquals(15.0, own.lines[0].time); assertFalse(own.needsLiningUp(200.0))
        // An upload YouTube has no times for, of another length: the words are there, but wait to be lined up.
        val stranger = LyricsSearch({ listOf(song) }, { emptyList() }, { url, json ->
            when {
                "/next" in url && "stranger" in json!! -> "{}"
                "/next" in url -> """{"browseEndpoint":{"browseId":"MPLYt_1"}}"""
                "/browse" in url -> timed
                "/search" in url -> "[]"
                else -> throw HttpException(404)
            }
        })
        assertTrue(LyricsRepo(folder, stranger).forVideo(remote, "stranger", 200.0)!!.needsLiningUp(200.0))
        assertFalse(LyricsRepo(folder, stranger).forVideo(remote, "stranger", 178.0)!!.needsLiningUp(178.0))
    }

    @Test fun `a listener's hunt finds the visitor who is given the times`() = runBlocking {
        var asked = 0
        val s = LyricsSearch({ emptyList() }, { emptyList() }, { url, _ -> if ("/next" in url) """{"browseEndpoint":{"browseId":"MPLYt_1"}}""" else if (++asked < 15) bare else timed })
        assertTrue(s.ofVideo("v", 200.0)!!.synced)
        assertTrue(asked <= 20, "$asked")
    }

    @Test fun `lyrics of another length from before are replaced along with their correction`() = runBlocking {
        val folder = Files.createTempDirectory("lyrics").toFile()
        val retimed = ArrayList<String>()
        val long = file.copy(duration = 192.4)
        val video = VideoCandidate("official", "Banjaara Mai Tera", "Banjaare", 192)
        File(folder, "f.lrc").writeText("[lucysource:YouTube Music]\n[lucylength:178.0]\n[00:01.00]Early")
        assertEquals("From the video", LyricsRepo(folder, search(videos = listOf(video)), retimed::add).find(long)!!.lines[0].text)
        assertEquals(listOf("f"), retimed)
        // A file brought its own lyrics, or had ones that fit: no search at all.
        calls.clear()
        for (text in listOf("[00:01.00]Mine", "[lucysource:x]\n[lucylength:192.0]\n[00:01.00]Mine")) {
            File(folder, "f.lrc").writeText(text)
            assertEquals("Mine", LyricsRepo(folder, search(), retimed::add).find(long)!!.lines[0].text)
        }
        assertTrue(calls.isEmpty()); assertEquals(1, retimed.size)
        folder.deleteRecursively(); Unit
    }

    @Test fun `stays the visitor who is given the times`() = runBlocking {
        val visitors = ArrayList<String?>()
        val store = File.createTempFile("visitor", null)
        val get: suspend (String, String?) -> String = { url, json ->
            if ("/next" in url) """{"browseEndpoint":{"browseId":"MPLYt_1"}}""" else if ("/browse" !in url) throw HttpException(404) else {
                val lucky = "lucky" in json!! || visitors.size == 4
                visitors += Regex("visitorData\":\"(\\w+)").find(json)?.groupValues?.get(1)
                (if (lucky) timed else bare).replaceFirst("{", """{"responseContext":{"visitorData":"${if (lucky) "lucky" else "plain"}"},""")
            }
        }
        repeat(2) { assertTrue(LyricsSearch({ listOf(song) }, { emptyList() }, get, store).find(file).lyrics!!.synced) }
        assertEquals(listOf(null, null, null, null, null, "lucky"), visitors)
        store.delete(); Unit
    }

    @Test fun `tells no lyrics from no answer`() = runBlocking {
        assertNull(search(lyrics = null) { "none" }.find(file).lyrics)
        assertFailsWith<IOException> { search(lyrics = "<html>") { throw IOException("offline") }.find(file) }
        val half = search(lyrics = bare) { throw IOException("offline") }.find(file)
        assertEquals(false, half.lyrics!!.synced); assertEquals(false, half.complete)
    }

    @Test fun `keeps lyrics for offline and replaces old bare words`() = runBlocking {
        val folder = Files.createTempDirectory("lyrics").toFile()
        val offline = LyricsSearch({ throw IOException("offline") }, { emptyList() }, { _, _ -> throw IOException("offline") })
        File(folder, "f.lrc").writeText("Old words")
        assertEquals("Old words", LyricsRepo(folder, offline).find(file)!!.lines[0].text)
        assertTrue(LyricsRepo(folder, search()).find(file)!!.synced)
        assertEquals("From YouTube", LyricsRepo(folder, offline).find(file)!!.lines[0].text)
        folder.deleteRecursively(); Unit
    }

    @Test fun `urdu lyrics give way to ones in known letters`() = runBlocking {
        val folder = Files.createTempDirectory("lyrics").toFile()
        val saved = File(folder, "f.lrc").apply { writeText("[lucysource:YouTube Music]\n[lucylength:178.0]\n[00:01.00]تیرے پیار میں") }
        val urdu = timed.replace("From YouTube", "تیرے پیار میں")
        val retimed = ArrayList<String>()
        // Nothing better: the old lyrics stay as they came, are shown in Hindi letters, and are not looked up again.
        assertEquals("तेरे प्यार में", LyricsRepo(folder, search(lyrics = urdu) { "none" }, retimed::add).find(file)!!.lines[0].text)
        assertTrue("تیرے پیار میں" in saved.readText())
        calls.clear()
        assertEquals(1.0, LyricsRepo(folder, search(), retimed::add).find(file)!!.lines[0].time); assertTrue(calls.isEmpty() && retimed.isEmpty())
        // A version for another length is no better.
        saved.writeText("[lucysource:YouTube Music]\n[lucylength:178.0]\n[00:01.00]تیرے پیار میں")
        assertEquals("तेरे प्यार में", LyricsRepo(folder, search(listOf(song.copy(duration = 200))) { "none" }, retimed::add).find(file)!!.lines[0].text)
        // LRCLIB knows it in Hindi letters.
        saved.writeText("[lucysource:YouTube Music]\n[lucylength:178.0]\n[00:01.00]تیرے پیار میں")
        val lrclib = search(lyrics = urdu) { """{"duration":178,"syncedLyrics":"[00:01.00]तेरे प्यार में हम"}""" }
        assertEquals("तेरे प्यार में हम", LyricsRepo(folder, lrclib, retimed::add).find(file)!!.lines[0].text)
        assertTrue(retimed.isEmpty())
    }

    @Test fun `half an answer is asked about again`() = runBlocking {
        val folder = Files.createTempDirectory("lyrics").toFile()
        var down = true
        val repo = LyricsRepo(folder, search(lyrics = bare) { if (down) throw IOException("down") else """{"duration":178,"syncedLyrics":"[00:01.00]From LRCLIB"}""" })
        assertEquals(false, repo.look(file).complete)
        down = false
        val r = repo.look(file)
        assertTrue(r.complete); assertEquals("From LRCLIB", r.lyrics!!.lines[0].text)
        assertEquals("From LRCLIB", repo.find(file)!!.lines[0].text)
    }
}
