package app.lucy.core

import app.lucy.core.dsp.BeatTracker
import app.lucy.core.dsp.beatMatch
import java.time.LocalDate
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FeaturesTest {
    private val day = LocalDate.of(2026, 12, 31)
    private val now = 1_798_700_000_000
    private fun song(i: Int, artist: String = "A${i % 5}", genre: String? = null) = Track("s$i", TrackKind.LOCAL, "Song $i", artist, genre = genre, duration = 200.0, uri = "content://x/$i", addedAt = now - 90 * 86_400_000L)

    @Test fun `hindi and nepali read the way people type them`() {
        for ((a, b) in listOf(
            "तुम ही हो" to "tum hi ho", "मेरा दिल" to "mera dil", "ज़िंदगी" to "zindagi", "मोहब्बत" to "mohabbat", "कमल" to "kamal", "मुझको" to "mujhko", "समझना" to "samajhna", "रात" to "raat", "नहीं" to "nahin",
            "तिम्रो माया" to "timro maya", "मन" to "man", "गर्छु" to "garchhu", "फूलको आँखामा" to "phulko ankhama", "प्रेम" to "prem", "१२" to "12", "Hello दिल" to "Hello dil",
        )) assertEquals(b, romanise(a), a)
    }

    @Test fun `a play counts after half a minute, once, and again on repeat`() {
        val m = ListeningMeter()
        var t = 0L
        var plays = 0
        var seconds = 0
        fun run(id: String, from: Int, to: Int) { for (s in from * 2..to * 2) { m.tick(id, s / 2.0, 200.0, t)?.let { plays += it.plays; seconds += it.seconds }; t += 500 } }
        run("a", 0, 29); assertEquals(0, plays)
        run("a", 29, 199); assertEquals(1, plays)
        run("a", 0, 40); assertEquals(2, plays)
        run("b", 0, 10); assertEquals(2, plays)
        assertTrue(seconds in 215..245, "$seconds")
        t += 3_600_000
        run("b", 10, 12)
        assertTrue(seconds < 250)
    }

    @Test fun `recap adds up and follows removed duplicates`() {
        var l = Listening()
        repeat(3) { l = l.adding(song(1), 1, 200, day.minusDays(it.toLong()), now) }
        l = l.adding(song(2), 1, 200, day, now).adding(song(6), 1, 200, day.minusYears(1), now)
        val year = l.recap("2026")
        assertEquals(listOf("s1", "s2"), year.songs.map { it.id })
        assertEquals(3, year.longestStreak)
        assertEquals(800 / 60, year.minutes)
        assertEquals(5, l.recap("").plays)
        val merged = l.recap("2026") { song(2) }
        assertEquals(4, merged.songs.single().heard.plays)
        assertEquals(l, l.joined(l))
    }

    @Test fun `mixes stay the same for a day and only hold songs on the phone`() {
        val songs = (1..60).map { song(it, genre = if (it % 2 == 0) "Pop" else "Rock") } + song(99).copy(uri = null)
        var l = Listening()
        for (i in 1..12) repeat(3) { l = l.adding(songs[i], 1, 200, day, now) }
        val a = dailyMixes(songs, l, day, now)
        assertEquals(a, dailyMixes(songs, l, day, now))
        assertTrue(a != dailyMixes(songs, l, day.plusDays(1), now))
        assertTrue(a.map { it.id }.containsAll(listOf("daily", "repeat", "artist0", "unheard")), "$a")
        assertTrue(a.all { m -> "s99" !in m.trackIds && m.trackIds.distinct().size == m.trackIds.size })
        assertEquals(emptyList(), dailyMixes(songs.take(5), l, day, now))
    }

    @Test fun `similar songs share the genre and are not repeats`() {
        val songs = (1..100).map { song(it, "A$it", if (it <= 50) "Pop" else "Metal") }
        val next = similarTo(listOf(songs[0]), songs, setOf("s1", "s2"), Listening(), 20, Random(1))
        assertEquals(20, next.size)
        assertTrue(next.none { it.id in setOf("s1", "s2") })
        assertTrue(next.count { it.genre == "Pop" } >= 14)
    }

    @Test fun `smart playlists fill themselves`() {
        val songs = (1..10).map { song(it).copy(liked = it <= 4, year = 2000 + it) }
        val l = Listening().adding(songs[0], 1, 200, day, now)
        assertEquals(listOf("s2", "s3", "s4"), SmartPlaylist("x", "x", liked = true, restedDays = 30).fill(songs, l, now).map { it.id })
        assertEquals(listOf("s5", "s6"), SmartPlaylist("x", "x", fromYear = 2005, limit = 2).fill(songs, l, now).map { it.id })
        assertEquals(listOf("s1"), SmartPlaylist("x", "x", minPlays = 1).fill(songs, l, now).map { it.id })
    }

    @Test fun `groups for browsing`() {
        val songs = listOf(song(1, "Beyoncé", "Pop; R&B").copy(folder = "Music/Old/"), song(2, "beyonce").copy(folder = "Music/New"))
        assertEquals(1, groupArtists(songs).size)
        assertEquals(listOf("Pop", "R&B", "No genre"), groupGenres(songs).map { it.name })
        assertEquals(listOf("New", "Old"), groupFolders(songs).map { it.name })
        assertEquals(2, filterTracks(songs, LibraryFilter.ALL, "beyonce").size)
    }

    @Test fun `earphones are found by loose names`() {
        val all = parseEarphones(java.io.File("../app/src/main/assets/earphones.txt").readText())
        assertTrue(all.size > 6000)
        assertTrue(all.all { it.eq.bands.size == 10 })
        assertTrue(searchEarphones(all, "airpods pro").first().name.startsWith("Apple AirPods Pro"))
        assertTrue(searchEarphones(all, "Moondrop Chu").isNotEmpty())
        assertTrue(searchEarphones(all, "vention loopjoy").isEmpty())
        assertEquals(EqSettings.FLAT, tuned(List(TUNE_STEPS.size) { 1 }))
    }

    private fun drums(bpm: Double, first: Double, seconds: Int, rate: Int = 22_050): FloatArray {
        val out = FloatArray(seconds * rate)
        val noise = Random(3)
        for (i in out.indices) {
            val t = i / rate.toDouble() - first
            val since = if (t < 0) 9.0 else t % (60 / bpm)
            val half = if (t < 0) 9.0 else (t + 30 / bpm) % (60 / bpm)
            out[i] = (0.7 * exp(-since * 18) * sin(2 * PI * 60 * since) + 0.15 * exp(-half * 60) * (noise.nextDouble() - 0.5) + 0.1 * sin(2 * PI * 330 * t) + 0.01 * noise.nextDouble()).toFloat()
        }
        return out
    }

    @Test fun `tempo and first beat are found, and free music has none`() {
        for ((bpm, first) in listOf(90.0 to 0.31, 124.0 to 0.12, 128.3 to 0.4, 174.0 to 0.2)) {
            val d = drums(bpm, first, 60)
            val b = assertNotNull(BeatTracker(22_050, 1).apply { add(d, d.size) }.beat(), "$bpm")
            // Half time is as good: joining songs allows for it.
            assertTrue(abs(b.bpm - bpm) < 0.15 || abs(b.bpm * 2 - bpm) < 0.2, "$bpm was ${b.bpm}")
            val period = 60 / bpm
            val off = abs((b.first - first + period * 1.5) % period - period / 2)
            assertTrue(off < 0.03, "$bpm phase off by $off")
        }
        val hum = FloatArray(22_050 * 40) { (0.3 * sin(2 * PI * 220 * it / 22_050) * (1 + 0.2 * sin(it / 40_000.0))).toFloat() }
        assertNull(BeatTracker(22_050, 1).apply { add(hum, hum.size) }.beat())
    }

    @Test fun `beats meet when songs are joined`() {
        val m = assertNotNull(beatMatch(124f, 0.1f, 200.0, 128f, 0.3f))
        // Started on the beat, they still meet three seconds later. Late by a tenth of a second, the new one is behind.
        assertEquals(0.0, m.beatsApart(200 + m.untilBeat + 3, m.first + 3 * m.speed), 1e-6)
        assertTrue(m.beatsApart(200 + m.untilBeat + 3.1, m.first + 3 * m.speed) in 0.19..0.22)
        assertNull(beatMatch(90f, 0f, 1.0, 128f, 0f))
        assertNotNull(beatMatch(87f, 0f, 1.0, 174f, 0f))
    }

    @Test fun `a file that turns up again is not new`() {
        val lost = song(1).copy(uri = null)
        assertTrue(lost.isMissing && !lost.isFull)
    }

    @Test fun `folding keeps Hindi and Nepali words apart`() {
        assertEquals("beyonce and jay z dont stop 2", fold("  Beyoncé & JAY-Z: Don’t Stop! (2)"))
        assertEquals("simon and garfunkel", fold("Simon&Garfunkel"))
        assertEquals("मेरो", fold("मेरो!"))
        assertTrue(fold("मेरो") != fold("मरो"))
        assertEquals("", fold(" - "))
        assertEquals("and", fold("&"))
    }

    @Test fun `the end of a word is written the way it is said`() {
        val words = mapOf("दर्द" to "dard", "दोस्त" to "dost", "मस्त" to "mast", "धर्म" to "dharm", "जन्म" to "janm", "मन्त्र" to "mantra", "सत्य" to "satya", "चन्द्र" to "chandra", "विश्व" to "vishva")
        for ((from, to) in words) assertEquals(to, romanise(from))
    }
}
