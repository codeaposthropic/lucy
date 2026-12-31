package app.lucy.core

import kotlinx.serialization.Serializable
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Finding the same song twice among the files on the phone. The extra file is moved to the trash, so any doubt
 * means that both stay: a missed duplicate costs a line in a list, a wrong one costs a song.
 */

/** A song taken out of the library because [keptId] is the same one. Everything needed to bring it back. */
@Serializable
data class RemovedSong(
    val track: Track,
    val keptId: String,
    val removedAt: Long,
    /** Playlists it was in. The kept copy took its place there. */
    val playlistIds: List<String> = emptyList(),
    val file: FileFate = FileFate.WAITING,
    /** Where Android's media store lists the file. Its own address stops working while it is in the trash. */
    val mediaUri: String? = null,
)

/** WAITING: to be moved to the phone's trash. TRASHED: Android has it. KEPT: it stays on the phone, and nobody is asked again. */
@Serializable
enum class FileFate { WAITING, TRASHED, KEPT }

data class Duplicate(val keep: Track, val drop: Track)

private val MARKS = Regex("[\\u0300-\\u036f]")
// Vowel signs of Hindi and other scripts are marks too, and leaving them out would make different words equal.
private val NOT_WORDS = Regex("[^\\p{L}\\p{N}\\p{M}]+")

private fun words(s: String): List<String> =
    Normalizer.normalize(s, Normalizer.Form.NFKD).replace(MARKS, "").lowercase().replace("&", " and ").replace(Regex("['’]"), "")
        .replace(NOT_WORDS, " ").trim().split(' ').filter { it.isNotEmpty() }

/** Words about the upload, not the song. Unlike [cleanTitle] this never drops a part that says anything else. */
private val UPLOAD = setOf("official", "music", "video", "audio", "lyric", "lyrics", "lyrical", "with", "visualizer", "visualiser", "mv", "hd", "hq", "uhd", "4k", "8k", "1080p", "720p", "full", "song")
private val PARTS = Regex("""[()\[\]{}|｜•]+""")
private val COPY = Regex("""\s*\((\d{1,2})\)$|\s+-\s+copy$""", RegexOption.IGNORE_CASE)

private fun titleKey(title: String): List<String> {
    val parts = title.split(PARTS).map(::words).filter { it.isNotEmpty() }
    val said = parts.filterNot { UPLOAD.containsAll(it) }.ifEmpty { return parts.flatten() }
    val last = said.last()
    // "Song Official Video". One such word alone may belong to the title.
    val tail = last.takeLastWhile { it in UPLOAD }.size
    return (if (tail in 2 until last.size) said.dropLast(1) + listOf(last.dropLast(tail)) else said).flatten()
}

private val CREDITS = Regex("""\s*[,;/&+]\s*|\s+(?:feat|ft|featuring|and|x)\b\.?\s*""", RegexOption.IGNORE_CASE)
private val NO_ARTIST = setOf("", "unknown artist", "unknown", "various artists", "various", "artist")

private fun artistKey(artist: String): Set<String> {
    if (words(artist).joinToString(" ") in NO_ARTIST) return emptySet()
    return cleanChannel(artist).split(CREDITS).map { words(it).joinToString(" ") }.filter { it !in NO_ARTIST }.toSet()
}

/** What makes another recording of a song. The file name counts as well, because corrected names no longer say it. */
private val VERSIONS = listOf(
    "live", "cover", "karaoke", "remix", "sped", "speed", "slowed", "slow", "reverb", "instrumental", "8d", "nightcore", "jhankar", "lofi", "lo fi",
    "acoustic", "unplugged", "demo", "edit", "extended", "mix", "mashup", "dj", "reprise", "version", "ver", "female", "male", "duet", "radio", "remaster", "remastered",
    "explicit", "clean", "bass boosted", "bassboosted", "acapella", "a cappella", "session", "concert", "part", "pt", "teaser", "trailer", "short", "shorts", "preview", "snippet",
)
private val ALBUM_VERSIONS = setOf("live", "unplugged", "acoustic", "karaoke", "instrumental", "remix", "concert", "session", "demo")

private fun versions(t: Track): Set<String> {
    fun of(s: String) = " ${words(s).joinToString(" ")} ".let { text -> VERSIONS.filter { " $it " in text } }
    return (of(t.title) + of(t.fileName?.substringBeforeLast('.').orEmpty()) + of(t.album).filter { it in ALBUM_VERSIONS }).toSet()
}

/** Several songs of one artist can carry these, so only the same album makes them the same. */
private val COMMON = Regex("""(intro|outro|interlude|skit|prelude|untitled|bonus|hidden|track|title|audio|recording)( ?track)?( ?\d+)?|\d+""")

/** Seconds. Two files of one recording differ by padding only; another cut of the song is mostly further off. */
private const val SAME_LENGTH = 3.0

private class Name(val title: List<String>, val artist: Set<String>, val album: List<String>)

private fun nameOf(t: Track): Name? {
    // "Song (1)" is what a phone calls a second copy, but only when the title was taken from the file's name.
    val stem = t.fileName?.substringBeforeLast('.').orEmpty()
    val title = titleKey(if (stem.endsWith(t.title)) t.title.replace(COPY, "") else t.title)
    val artist = artistKey(t.artist)
    if (title.isEmpty() || artist.isEmpty() || t.duration <= 0) return null
    return Name(title, artist, if (COMMON.matches(title.joinToString(" "))) words(t.album).ifEmpty { return null } else emptyList())
}

/** Better first. Of equals the one that was there first, so that the choice never flips. */
private val BETTER = compareByDescending<Track> { it.lossless }
    .thenByDescending { if (it.lossless) (it.bitDepth ?: 16) * 1_000_000L + (it.sampleRate ?: 0) else (it.bitrate ?: 0).toLong() * if (it.codec in setOf("AAC", "Opus", "OGG")) 2 else 1 }
    .thenByDescending { it.replayGain != null }.thenBy { it.addedAt }.thenBy { it.id }

/**
 * Songs that are in [tracks] more than once. Only files from the phone count: songs downloaded inside Lucy are
 * her only copy. [ready] says whether a song's names are final. Songs in [apart] were brought back by hand, and
 * the pairs in [different] have the same names but did not sound the same.
 */
fun findDuplicates(tracks: List<Track>, apart: Set<String> = emptySet(), different: Set<String> = emptySet(), ready: (Track) -> Boolean = { true }): List<Duplicate> {
    val out = ArrayList<Duplicate>()
    tracks.filter { it.kind == TrackKind.LOCAL && it.uri != null && it.id !in apart && ready(it) }
        .mapNotNull { t -> nameOf(t)?.let { Triple(it.title, it.artist, it.album) to t } }
        .groupBy({ it.first }, { it.second }).values.filter { it.size > 1 }
        .forEach { same ->
            for ((_, versions) in same.groupBy(::versions)) {
                val kept = ArrayList<Track>()
                for (t in versions.sortedWith(BETTER)) {
                    val twin = kept.filter { abs(it.duration - t.duration) <= SAME_LENGTH && pairKey(it.id, t.id) !in different }.minByOrNull { abs(it.duration - t.duration) }
                    if (twin == null) kept += t else out += Duplicate(twin, t)
                }
            }
        }
    return out
}

fun pairKey(a: String, b: String) = if (a < b) "$a $b" else "$b $a"

/** How the loudness of a song moves, twenty steps a second. Two files of one recording move together. */
class LoudnessShape {
    private var steps = FloatArray(8192)
    private var count = 0
    private var sum = 0.0
    private var held = 0
    var seconds = 0.0
        private set

    fun add(data: FloatArray, frames: Int, channels: Int, rate: Int) {
        val size = rate / STEPS
        for (f in 0 until frames) {
            var v = 0f
            for (c in 0 until channels) v += data[f * channels + c]
            v /= channels
            sum += v * v
            if (++held == size) {
                if (count == steps.size) steps = steps.copyOf(count * 2)
                steps[count++] = sqrt(sum / held).toFloat()
                sum = 0.0
                held = 0
            }
        }
        seconds += frames.toDouble() / rate
    }

    /** Evened out over a fifth of a second, so that half a step between two files does not matter. */
    private fun smooth() = FloatArray((count - 3).coerceAtLeast(0)) { (steps[it] + steps[it + 1] + steps[it + 2] + steps[it + 3]) / 4 }

    /** 1 for the same recording, near 0 for songs that have nothing in common. Silence at the start may differ. */
    fun likeness(other: LoudnessShape): Double {
        val a = smooth()
        val b = other.smooth()
        return (-MAX_SHIFT..MAX_SHIFT).maxOf { shift -> correlation(a, b, shift) }
    }

    private fun correlation(a: FloatArray, b: FloatArray, shift: Int): Double {
        val from = maxOf(0, -shift)
        val n = minOf(a.size, b.size - shift) - from
        if (n < 10 * STEPS) return 0.0
        var ma = 0.0
        var mb = 0.0
        for (i in from until from + n) { ma += a[i]; mb += b[i + shift] }
        ma /= n
        mb /= n
        var ab = 0.0
        var aa = 0.0
        var bb = 0.0
        for (i in from until from + n) { val x = a[i] - ma; val y = b[i + shift] - mb; ab += x * y; aa += x * x; bb += y * y }
        return if (aa <= 1e-9 || bb <= 1e-9) 0.0 else ab / sqrt(aa * bb)
    }

    companion object {
        private const val STEPS = 20
        private const val MAX_SHIFT = 4 * STEPS
        /** Above this two files hold the same recording, also when one was compressed harder. */
        const val SAME = 0.85
    }
}
