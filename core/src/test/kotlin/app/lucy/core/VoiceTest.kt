package app.lucy.core

import app.lucy.core.dsp.VoiceCurve
import app.lucy.core.dsp.Windows
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VoiceTest {
    private class Song(val name: String, val voice: VoiceCurve, val lines: List<LyricLine>)

    /** What the model heard in seven songs of a freely shared album, and when their lines are sung. The words themselves are left out. */
    private val songs = Json.parseToJsonElement(javaClass.getResource("/voices.json")!!.readText()).jsonArray.map { it.jsonObject }.map { o ->
        fun hex(k: String) = o[k]!!.jsonPrimitive.content.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val lines = ArrayList<LyricLine>()
        for (l in o["lines"]!!.jsonArray.map { it.jsonArray }) {
            val from = l[0].jsonPrimitive.double
            lines += LyricLine(from, "x".repeat(l[2].jsonPrimitive.int))
            lines += LyricLine(l[1].jsonPrimitive.double, "")
        }
        Song(o["name"]!!.jsonPrimitive.content, VoiceCurve.of(hex("sing") + hex("speak")), lines.sortedBy { it.time })
    }

    @Test fun `finds where the words are sung, whatever the lyrics say`() {
        for (s in songs) for (late in listOf(0.0, 6.0, 22.5, -12.0)) {
            val told = s.lines.map { it.copy(time = it.time - late) }.filter { it.time >= 0 }
            val heard = assertNotNull(s.voice.shiftOf(told), "${s.name} $late")
            assertTrue(abs(heard - late) <= 0.6, "${s.name} $late $heard")
        }
    }

    @Test fun `never wrong, even when a good part of the lyrics is missing`() {
        for (s in songs) {
            val told = s.lines.map { it.copy(time = it.time - 40) }.filter { it.time >= 0 }
            s.voice.shiftOf(told)?.let { assertTrue(abs(it - 40) <= 0.6, "${s.name} $it") }
        }
    }

    @Test fun `says nothing about somebody else's lyrics`() {
        for (a in songs) for (b in songs) if (a !== b) assertNull(a.voice.shiftOf(b.lines), "${a.name} with ${b.name}")
    }

    @Test fun `too little to go by`() {
        assertNull(songs[0].voice.shiftOf(songs[0].lines.take(6)))
        assertNull(VoiceCurve.of(ByteArray(40)).shiftOf(songs[0].lines))
    }

    @Test fun `windows keep the voice and drop what would fold into it`() {
        fun level(hz: Double, rate: Int): Double {
            var sum = 0.0; var n = 0
            val w = Windows(rate, 2) { for (x in it) { sum += x * x; n++ } }
            val block = FloatArray(2 * 1000)
            for (b in 0 until rate * 3 / 1000) { for (i in 0 until 1000) { val x = sin(2 * PI * hz * (b * 1000 + i) / rate).toFloat(); block[2 * i] = x; block[2 * i + 1] = x }; w.add(block, 1000) }
            assertEquals(6, n / Windows.SIZE, "$rate")
            return sqrt(sum / n)
        }
        for (rate in listOf(8000, 16000, 22050, 44100, 48000, 96000)) assertEquals(0.707, level(1000.0, rate), 0.02, "$rate")
        assertTrue(level(11_000.0, 44100) < 0.01); assertTrue(level(15_000.0, 48000) < 0.01)
    }

    private fun song(genre: String? = null, sound: List<Int>? = null, words: List<String> = emptyList()) =
        Track("x", TrackKind.LOCAL, "T", "A", uri = "u", genre = genre, sound = sound, theme = themeOf(words), hasLyrics = words.isNotEmpty())

    @Test fun `songs land in the albums they belong in`() {
        val love = List(4) { "Tere pyar mein dil" } + List(4) { "aur kya kahoon" }
        assertEquals(setOf(Mood.ROMANTIC), moodsOf(song(words = love)))
        assertEquals(setOf(Mood.ROMANTIC), moodsOf(song(words = List(3) { "तिमीलाई माया गर्छु" } + List(6) { "यो बाटो" })))
        assertEquals(setOf(Mood.SAD), moodsOf(song(words = List(3) { "I'm crying alone" } + List(7) { "on the road" })))
        assertEquals(setOf(Mood.HIPHOP), moodsOf(song("Hip-Hop/Rap")))
        assertTrue(Mood.POP in moodsOf(song("Indian Pop")))
        assertEquals(setOf(Mood.DEVOTIONAL), moodsOf(song(words = List(6) { "जय श्री राम" } + List(4) { "प्रेम से बोलो" })))
        fun sound(vararg p: Pair<Int, Float>) = soundOf(FloatArray(521).also { a -> p.forEach { (k, v) -> a[k] = v } })
        // As the model heard "Head Down" and "Lights in the Sky".
        assertEquals(setOf(Mood.ROCK), moodsOf(song(sound = sound(214 to .033f, 215 to .016f, 216 to .013f, 24 to .007f, 234 to .009f))))
        assertEquals(setOf(Mood.CALM, Mood.POP), moodsOf(song(sound = sound(266 to .018f, 273 to .011f, 272 to .009f, 232 to .008f, 24 to .004f))))
        assertEquals(emptySet(), moodsOf(song()))
    }

    @Test fun `an album needs a few songs, and leaves the library alone`() {
        val rock = List(5) { song("Rock").copy(id = "$it") }
        assertEquals(listOf(Mood.ROCK to rock), moodAlbums(rock + song("Jazz")))
    }
}
