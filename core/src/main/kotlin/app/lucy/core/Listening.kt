package app.lucy.core

import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.YearMonth

/** How often and how long something was heard. */
@Serializable
data class Heard(val plays: Int = 0, val seconds: Int = 0) {
    operator fun plus(o: Heard) = Heard(plays + o.plays, seconds + o.seconds)
}

/** Kept with the counts, so a song still has a name in the recap after it left the library. */
@Serializable
data class SongTag(val title: String, val artist: String, val lastPlayed: Long = 0)

/** What was listened to. It is added up by month and by day, so years of music stay a small file. */
@Serializable
data class Listening(
    /** "2026-12" to track id to counts. */
    val months: Map<String, Map<String, Heard>> = emptyMap(),
    /** "2026-12-31" to seconds. */
    val days: Map<String, Int> = emptyMap(),
    val songs: Map<String, SongTag> = emptyMap(),
) {
    fun adding(track: Track, plays: Int, seconds: Int, day: LocalDate, now: Long): Listening {
        val month = YearMonth.from(day).toString()
        val inMonth = months[month].orEmpty()
        val before = songs[track.id]?.lastPlayed ?: 0
        return Listening(
            months + (month to inMonth + (track.id to (inMonth[track.id] ?: Heard()) + Heard(plays, seconds))),
            days + (day.toString() to (days[day.toString()] ?: 0) + seconds),
            songs + (track.id to SongTag(track.title, track.artist, if (plays > 0) now else before)),
        )
    }

    /** Joins a backup with what is here. The larger count wins, so restoring twice doubles nothing. */
    fun joined(o: Listening): Listening {
        fun larger(a: Heard?, b: Heard?) = Heard(maxOf(a?.plays ?: 0, b?.plays ?: 0), maxOf(a?.seconds ?: 0, b?.seconds ?: 0))
        return Listening(
            (months.keys + o.months.keys).associateWith { m -> val a = months[m].orEmpty(); val b = o.months[m].orEmpty(); (a.keys + b.keys).associateWith { larger(a[it], b[it]) } },
            (days.keys + o.days.keys).associateWith { maxOf(days[it] ?: 0, o.days[it] ?: 0) },
            (songs.keys + o.songs.keys).associateWith { id -> listOfNotNull(songs[id], o.songs[id]).maxBy { it.lastPlayed } },
        )
    }

    /** Counts by track over the months for which [wanted] says yes. */
    fun counts(wanted: (String) -> Boolean = { true }): Map<String, Heard> {
        val out = HashMap<String, Heard>()
        for ((m, songs) in months) if (wanted(m)) for ((id, h) in songs) out[id] = (out[id] ?: Heard()) + h
        return out
    }
}

/** Turns the ticks of a player into plays. A song counts after 30 seconds, or half of it when it is short. */
class ListeningMeter {
    class Result(val plays: Int, val seconds: Int)
    private var id: String? = null
    private var clock = 0L
    private var at = 0.0
    private var heard = 0.0
    private var kept = 0.0
    private var counted = false

    /** Call a few times a second while [id] sounds. Returns something to store now and then. */
    fun tick(id: String, position: Double, duration: Double, now: Long): Result? {
        // Back at the start after most of it was heard: the song repeats.
        val again = id == this.id && counted && position < 3 && at > position + 10
        if (id != this.id || again) { this.id = id; heard = 0.0; counted = false; clock = now }
        val passed = (now - clock) / 1000.0
        clock = now
        at = position
        // A longer gap means it was paused.
        if (passed in 0.0..2.0) { heard += passed; kept += passed }
        val play = !counted && heard >= (if (duration > 0) minOf(30.0, duration / 2) else 30.0)
        if (play) counted = true
        return if (play || kept >= 15) take(if (play) 1 else 0) else null
    }

    private fun take(plays: Int) = Result(plays, kept.toInt()).also { kept -= kept.toInt() }
}

class Ranked(val id: String, val title: String, val artist: String, val heard: Heard)
class RankedArtist(val name: String, val heard: Heard, /** Their most played song, for a picture. */ val top: String)

class Recap(
    val minutes: Int, val plays: Int, val songs: List<Ranked>, val artists: List<RankedArtist>, val differentSongs: Int, val differentArtists: Int,
    val daysListened: Int, val longestStreak: Int, val busiestDay: Pair<LocalDate, Int>?, val busiestMonth: YearMonth?,
)

/**
 * The listening of a period. [period] is the start of the date: "2026-12" for a month, "2026" for a year, "" for everything.
 * [resolve] leads the id of a removed duplicate to the copy that was kept.
 */
fun Listening.recap(period: String, resolve: (String) -> Track? = { null }): Recap {
    val months = months.filterKeys { it.startsWith(period) }
    val by = LinkedHashMap<String, Ranked>()
    for ((id, h) in counts { it in months }) {
        val t = resolve(id)
        val tag = songs[id]
        val key = t?.id ?: id
        val before = by[key]
        by[key] = Ranked(key, t?.title ?: tag?.title ?: continue, t?.artist ?: tag?.artist.orEmpty(), (before?.heard ?: Heard()) + h)
    }
    val ranked = by.values.filter { it.heard.plays > 0 }.sortedWith(compareByDescending<Ranked> { it.heard.plays }.thenByDescending { it.heard.seconds }.thenBy { it.title })
    val artists = by.values.filter { it.artist.isNotEmpty() && fold(it.artist) != "unknown artist" }.groupBy { normalise(it.artist).ifEmpty { it.artist } }.values
        .map { l -> l.maxBy { it.heard.plays }.let { top -> RankedArtist(top.artist, l.fold(Heard()) { s, r -> s + r.heard }, top.id) } }
        .sortedWith(compareByDescending<RankedArtist> { it.heard.seconds }.thenBy { it.name })
    val days = days.filter { it.key.startsWith(period) && it.value >= 60 }.mapKeys { LocalDate.parse(it.key) }.toSortedMap()
    var streak = 0
    var longest = 0
    var last: LocalDate? = null
    for (d in days.keys) { streak = if (last?.plusDays(1) == d) streak + 1 else 1; longest = maxOf(longest, streak); last = d }
    return Recap(
        by.values.sumOf { it.heard.seconds } / 60, ranked.sumOf { it.heard.plays }, ranked, artists, ranked.size, artists.count { it.heard.plays > 0 }, days.size, longest,
        days.entries.maxByOrNull { it.value }?.let { it.key to it.value / 60 },
        months.maxByOrNull { m -> m.value.values.sumOf { it.seconds } }?.key?.let(YearMonth::parse),
    )
}
