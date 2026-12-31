package app.lucy.core

import app.lucy.core.dsp.DemoSynth
import kotlin.random.Random
import kotlin.test.*

class DuplicatesTest {
    private var next = 0
    private fun song(title: String, artist: String = "Banjaare", length: Double = 180.0, file: String = "$title.mp3", album: String = "", bitrate: Int = 128_000, lossless: Boolean = false) =
        Track("l${next++}", TrackKind.LOCAL, title, artist, album, duration = length, codec = if (lossless) "FLAC" else "MP3", lossless = lossless, bitrate = bitrate, uri = "content://x/$next", fileName = file, addedAt = next.toLong())
    private fun same(a: Track, b: Track) = findDuplicates(listOf(a, b)).size == 1

    @Test fun `same title and artist is a duplicate`() {
        assertTrue(same(song("Barsaat"), song("barsaat (Official Video)")))
        assertTrue(same(song("Barsaat", "Banjaare & Roni"), song("Barsaat", "Roni, Banjaare", 181.5)))
        assertTrue(same(song("Barsaat [Official Audio]"), song("Barsaat Official Music Video")))
        assertTrue(same(song("Déjà Vu"), song("Deja vu")))
        assertTrue(same(song("Barsaat"), song("Barsaat (1)")))
        assertTrue(same(song("कल हो ना हो"), song("कल हो ना हो (Lyrics)")))
    }

    @Test fun `anything in doubt stays`() {
        assertFalse(same(song("Barsaat"), song("Barsaat", "Arijit Singh")), "other artist")
        assertFalse(same(song("Barsaat"), song("Barsaat", "Banjaare & Roni")), "one artist more")
        assertFalse(same(song("Barsaat", "Unknown artist"), song("Barsaat", "Unknown artist")), "no artist")
        assertFalse(same(song("Barsaat"), song("Barsaat", length = 190.0)), "other length")
        assertFalse(same(song("Barsaat", length = 0.0), song("Barsaat", length = 0.0)), "unknown length")
        for (v in listOf("Live", "Remix", "Slowed + Reverb", "Lofi", "Female Version", "Clean", "Official Live Video", "Part 2", "Remastered 2011", "feat. Roni"))
            assertFalse(same(song("Barsaat"), song("Barsaat ($v)")), v)
        assertFalse(same(song("Barsaat"), song("Barsaat", file = "Banjaare - Barsaat (Slowed).mp3")), "only the file name says it")
        assertFalse(same(song("Barsaat"), song("Barsaat", album = "Live at Wembley")), "live album")
        assertFalse(same(song("Intro", album = "One"), song("Intro", album = "Two")), "common title")
        // Vowel signs are the only difference here.
        assertFalse(same(song("की"), song("का")), "Hindi")
        assertFalse(same(song("+"), song("÷")), "no words")
        assertFalse(same(song("Official Music"), song("Official")), "nothing but upload words")
    }

    @Test fun `the better file stays and other sources are left alone`() {
        val low = song("Barsaat"); val high = song("Barsaat", bitrate = 320_000); val flac = song("Barsaat", lossless = true)
        assertEquals(setOf(low.id, high.id), findDuplicates(listOf(low, high, flac)).onEach { assertEquals(flac.id, it.keep.id) }.map { it.drop.id }.toSet())
        assertEquals(low.id, findDuplicates(listOf(song("Barsaat").copy(addedAt = 99), low)).single().keep.id)
        assertTrue(findDuplicates(listOf(low, high.copy(kind = TrackKind.REMOTE))).isEmpty())
        assertTrue(findDuplicates(listOf(low, high), apart = setOf(low.id)).isEmpty())
        assertTrue(findDuplicates(listOf(low, high), different = setOf(pairKey(high.id, low.id))).isEmpty())
        assertTrue(findDuplicates(listOf(low, high)) { it.id != low.id }.isEmpty())
    }

    private fun shape(pcm: FloatArray, rate: Int) = LoudnessShape().apply { add(pcm, pcm.size, 1, rate) }

    @Test fun `hears whether two files are one recording`() {
        val rate = 44_100
        val songs = DemoSynth.tracks().map { t -> DemoSynth.render(t.id).let { s -> FloatArray(s.size / 2) { s[2 * it] / 2 + s[2 * it + 1] / 2 } } }
        for ((i, a) in songs.withIndex()) {
            val r = Random(i)
            // Quieter, with noise, and a second and a bit of silence in front.
            val copy = FloatArray(a.size + 50_000) { k -> (if (k < 50_000) 0f else a[k - 50_000] * 0.6f) + (r.nextFloat() - 0.5f) * 0.01f }
            val same = shape(a, rate).likeness(shape(copy, rate))
            println("same $i: $same")
            assertTrue(same > LoudnessShape.SAME)
            for (j in 0 until i) { val other = shape(a, rate).likeness(shape(songs[j], rate)); println("$i with $j: $other"); assertTrue(other < LoudnessShape.SAME) }
        }
    }
}
