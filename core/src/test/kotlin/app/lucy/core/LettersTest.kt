package app.lucy.core

import kotlin.test.*

class LettersTest {
    private fun songs(vararg titles: String) = byLetter(titles.map { Track(it, TrackKind.LOCAL, it, "x") })
    private fun LetteredSongs.stop(l: String) = stops.single { it.label == l }

    @Test fun `files songs under the letter people look for`() {
        val s = songs("zoo", "Banjaare", "(Intro) Alone", "Élan", "Eagle", "Every", "10 Days", "2 Days", "...", "क़िस्मत", "अगर तुम", "कल हो ना हो", "夜曲", "一", "Ömer", "\"Echo\"")
        assertEquals(listOf("...", "2 Days", "10 Days", "Banjaare", "Eagle", "\"Echo\"", "Élan", "Every", "(Intro) Alone", "Ömer", "zoo", "अगर तुम", "कल हो ना हो", "क़िस्मत", "一", "夜曲"), s.tracks.map { it.title })
        assertEquals(listOf("#") + ('A'..'Z').map { "$it" } + listOf("अ", "क", "字"), s.stops.map { it.label })
        assertEquals(LetterStop("E", 4, true), s.stop("E"))
        assertEquals(LetterStop("क", 12, true), s.stop("क"))
        assertEquals(LetterStop("字", 14, true), s.stop("字"))
        // A letter without songs leads to the next one that has some.
        assertEquals(LetterStop("A", 3, false), s.stop("A"))
        assertEquals(LetterStop("P", 10, false), s.stop("P"))
        for ((i, t) in s.tracks.withIndex()) assertTrue(s.stops[s.stopAt(i)].let { it.used && it.at <= i }, t.title)
        assertEquals("E", s.stops[s.stopAt(7)].label)
    }

    @Test fun `letters past the last song lead to the last group`() {
        val s = songs("Apple", "Bee", "Boat")
        assertEquals(26, s.stops.size)
        assertEquals(1, s.stop("Z").at)
        assertTrue(byLetter(emptyList()).stops.none { it.used })
    }
}
