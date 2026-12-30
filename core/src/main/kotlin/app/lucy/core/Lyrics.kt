package app.lucy.core

import kotlin.math.max

private val STAMP = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
private val OFFSET = Regex("""^\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)
private val HEADER = Regex("""^\[[a-z#]+:.*]\s*$""", RegexOption.IGNORE_CASE)
private val WORD_STAMP = Regex("""<\d+:\d+(?:[.:]\d+)?>""")

fun parseLrc(text: String, source: String, duration: Double? = null): Lyrics? {
    val timed = ArrayList<LyricLine>()
    val plain = ArrayList<String>()
    var offset = 0.0
    for (raw in text.removePrefix("\uFEFF").lines()) {
        OFFSET.find(raw)?.let { offset = it.groupValues[1].toInt() / 1000.0 }
        if (OFFSET.containsMatchIn(raw) || HEADER.matches(raw)) continue
        val stamps = STAMP.findAll(raw).toList()
        val words = raw.replace(STAMP, "").replace(WORD_STAMP, "").replace(Regex("\\s+"), " ").trim()
        if (stamps.isEmpty()) { plain += words; continue }
        for (s in stamps) {
            val (m, sec, frac) = s.destructured
            timed += LyricLine(m.toInt() * 60 + sec.toInt() + (if (frac.isEmpty()) 0.0 else "0.$frac".toDouble()), words)
        }
    }
    if (timed.isNotEmpty()) {
        // A positive LRC offset shows lyrics sooner.
        return Lyrics(true, timed.map { it.copy(time = max(0.0, it.time - offset)) }.sortedBy { it.time }, source, duration)
    }
    val lines = plain.dropWhile { it.isEmpty() }.dropLastWhile { it.isEmpty() }
    return if (lines.isEmpty()) null else Lyrics(false, lines.map { LyricLine(0.0, it) }, source, duration)
}

/** Index of the line sung at [time], or -1 before the first. */
fun activeLine(lines: List<LyricLine>, time: Double): Int {
    var lo = 0
    var hi = lines.size - 1
    var found = -1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (lines[mid].time <= time) { found = mid; lo = mid + 1 } else hi = mid - 1
    }
    return found
}

/**
 * @property nudgeMs user correction; positive shows lyrics sooner
 * @property latencyMs output delay of the active device; what you hear lags the clock by this much
 * @property clipStart where in the song a 30 second clip begins, in seconds
 */
data class LyricTiming(val nudgeMs: Int = 0, val latencyMs: Int = 0, val clipStart: Double = 0.0) {
    fun lyricTime(position: Double) = position + clipStart + (nudgeMs - latencyMs) / 1000.0

    /** The clip start that makes [lineTime] the active line at [position]. */
    fun aligned(lineTime: Double, position: Double) = copy(clipStart = 0.0).let { copy(clipStart = lineTime + 0.01 - it.lyricTime(position)) }

    /** The media position at which [lineTime] becomes active. */
    fun seekFor(lineTime: Double) = max(0.0, lineTime + 0.01 - clipStart - (nudgeMs - latencyMs) / 1000.0)
}
