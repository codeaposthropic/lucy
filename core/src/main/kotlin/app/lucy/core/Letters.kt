package app.lucy.core

import java.text.Normalizer

/** One letter on the side bar. [at] is where its songs start or, when it has none, where the next letter's do. */
data class LetterStop(val label: String, val at: Int, val used: Boolean)

/** Songs in title order with the letters that jump through them. The letters always follow the order of the list. */
class LetteredSongs(val tracks: List<Track>, val stops: List<LetterStop>) {
    /** The letter that the song at [index] is filed under. */
    fun stopAt(index: Int): Int = stops.indices.lastOrNull { stops[it].used && stops[it].at <= index } ?: 0
}

private const val OTHER = "#"
private val ACCENTS = Regex("[\\u0300-\\u036f]")

/** "É" files under "E" and an opening bracket or quote is skipped. Vowel signs of Hindi and other scripts stay. */
private fun sortName(title: String) = Normalizer.normalize(title, Normalizer.Form.NFD).replace(ACCENTS, "").dropWhile { !it.isLetterOrDigit() && !it.isSurrogate() }

private fun letterOf(name: String): String {
    if (name.isEmpty()) return OTHER
    val c = name.codePointAt(0)
    return when {
        !Character.isLetter(c) -> OTHER
        // Thousands of characters, so they share one stop.
        Character.isIdeographic(c) -> "字"
        else -> String(Character.toChars(Character.toUpperCase(c)))
    }
}

/** Numbers and symbols first, then A to Z, then the first letters of any other script in the library. */
fun byLetter(tracks: List<Track>): LetteredSongs {
    class Entry(val track: Track, val name: String, val letter: String)
    val order = compareBy<Entry> { it.letter != OTHER }.thenBy { it.letter.codePointAt(0) }.thenBy(NATURAL) { it.name }.thenBy { it.track.title }
    val sorted = tracks.map { t -> sortName(t.title).let { Entry(t, it, letterOf(it)) } }.sortedWith(order)
    val starts = LinkedHashMap<String, Int>()
    sorted.forEachIndexed { i, e -> starts.putIfAbsent(e.letter, i) }
    val latin = ('A'..'Z').map { it.toString() }
    val labels = listOf(OTHER).filter { it in starts } + latin + starts.keys.filter { it != OTHER && it !in latin }
    var next = starts.values.lastOrNull() ?: 0
    val stops = labels.asReversed().map { l -> LetterStop(l, starts[l]?.also { next = it } ?: next, l in starts) }.asReversed()
    return LetteredSongs(sorted.map { it.track }, stops)
}
