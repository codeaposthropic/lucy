package app.lucy.ui

import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lucy.R
import app.lucy.core.Listening
import app.lucy.core.Recap
import app.lucy.core.fold
import app.lucy.core.groupArtists
import app.lucy.core.recap
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

fun spell(minutes: Int) = if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"

private fun times(n: Int) = if (n == 1) "1 play" else "$n plays"
private fun month(m: YearMonth) = m.month.getDisplayName(TextStyle.FULL_STANDALONE, Locale.getDefault()) + if (m.year == LocalDate.now().year) "" else " ${m.year}"

/** The periods to choose from: this month, the years, everything, and then earlier months. */
private fun periods(heard: Listening): List<Pair<String, String>> {
    val now = YearMonth.now()
    val months = heard.months.keys.map(YearMonth::parse).filter { it != now }.sortedDescending()
    val years = (months.map { it.year } + now.year).distinct().sortedDescending()
    return listOf("$now" to "This month") + years.map { "$it" to "$it" } + ("" to "All time") + months.map { "$it" to month(it) }
}

@Composable
fun StatsScreen(padding: PaddingValues) {
    val model = LocalModel.current
    val context = LocalContext.current
    val heard by model.app.listening.state.collectAsState()
    val data by model.library.store.state.collectAsState()
    val periods = remember(heard.months.keys) { periods(heard) }
    // In January the year that has just ended is what people look for.
    var period by rememberSaveable { mutableStateOf(LocalDate.now().let { d -> if (d.monthValue == 1 && heard.months.keys.any { it.startsWith("${d.year - 1}") }) "${d.year - 1}" else if (d.monthValue == 12) "${d.year}" else "${YearMonth.from(d)}" }) }
    val r = remember(heard, period, data.tracks) { heard.recap(period, model.library::find) }
    var all by rememberSaveable(period) { mutableStateOf(false) }
    val songs = remember(r) { r.songs.take(50).mapNotNull { model.library.find(it.id) } }
    LazyColumn(contentPadding = padding, modifier = Modifier.fillMaxSize()) {
        item {
            Row(Modifier.padding(horizontal = 6.dp, vertical = 4.dp)) {
                IconAction(R.drawable.ic_chevron_left, "Back") { model.back() }
                Spacer(Modifier.weight(1f))
                if (r.plays > 0) IconAction(R.drawable.ic_share, "Share", Ink.soft, 19.dp) {
                    runCatching { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, words(r, periods.firstOrNull { it.first == period }?.second.orEmpty())), null)) }
                }
            }
            Label(if (period.length == 4) "Your $period in music" else "Your listening", Type.hero, modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 14.dp), lines = 2)
            Choices(periods, periods.firstOrNull { it.first == period } ?: periods[0], { it.second }) { period = it.first }
        }
        if (r.minutes == 0 && r.plays == 0) {
            item { Empty("Nothing counted here yet", "Lucy counts what you play from now on, on this phone only. A song counts after 30 seconds.", R.drawable.ic_chart_column) }
            return@LazyColumn
        }
        item {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 22.dp)) {
                Label(spell(r.minutes), Type.hero.copy(fontSize = 40.sp, lineHeight = 46.sp), accent)
                Label("of music", Type.body, Ink.soft)
                Row(Modifier.padding(top = 18.dp)) { Fact("${r.plays}", "plays"); Fact("${r.differentSongs}", "songs"); Fact("${r.differentArtists}", "artists") }
                val more = listOfNotNull(
                    r.busiestDay?.let { (d, m) -> "Busiest day: ${d.format(DateTimeFormatter.ofPattern("d MMMM"))}, ${spell(m)}" },
                    r.busiestMonth?.takeIf { period.length != 7 }?.let { "Busiest month: ${month(it)}" },
                    r.longestStreak.takeIf { it > 1 }?.let { "Longest run: $it days in a row" },
                )
                if (more.isNotEmpty()) Label(more.joinToString("\n"), Type.body, Ink.soft, Modifier.padding(top = 16.dp), lines = 4)
            }
        }
        item { Bars(heard, period) }
        if (r.artists.isNotEmpty()) {
            item { SectionTitle("Top artists") }
            itemsIndexed(r.artists.take(5)) { i, a ->
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { groupArtists(data.tracks).firstOrNull { it.key == fold(a.name) }?.let { model.open(Detail.OfArtist(it.key)) } ?: model.app.message("${a.name} is no longer in your library") }.padding(horizontal = 20.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    Label("${i + 1}", Type.mono, Ink.faint, Modifier.width(26.dp))
                    Cover(model.library.find(a.top), Modifier.size(46.dp), 23.dp)
                    Label(a.name, Type.row, modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
                    Label(spell(a.heard.seconds / 60), Type.mono, Ink.faint)
                }
            }
        }
        if (r.songs.isNotEmpty()) {
            item {
                SectionTitle("Top songs")
                if (songs.size > 1) Row(Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MainButton("Play", R.drawable.ic_play) { model.play(songs[0], songs) }
                    QuietButton("Save as playlist", R.drawable.ic_plus) {
                        model.library.createPlaylist("Top songs, ${periods.firstOrNull { it.first == period }?.second?.let { if (period.length == 7) month(YearMonth.parse(period)) else it.lowercase() }}", songs.map { it.id })
                        model.app.message("Saved to your playlists")
                    }
                }
            }
            itemsIndexed(r.songs.take(if (all) 50 else 10), key = { _, s -> s.id }) { i, s ->
                val track = model.library.find(s.id)
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Play") { if (track != null) model.play(track, songs) else model.app.message("That song is no longer in your library") }.padding(horizontal = 20.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    Label("${i + 1}", Type.mono, Ink.faint, Modifier.width(26.dp))
                    Cover(track, Modifier.size(46.dp), 6.dp)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) { Label(s.title, Type.row); Label(s.artist, Type.small, Ink.soft) }
                    Label(times(s.heard.plays), Type.mono, Ink.faint)
                }
            }
            if (!all && r.songs.size > 10) item { ShowAll("Show ${minOf(50, r.songs.size)}") { all = true } }
        }
        item { Label("Counted on this phone. Nothing is sent anywhere.", Type.small, Ink.faint, Modifier.padding(20.dp)) }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.Fact(number: String, name: String) =
    Column(Modifier.weight(1f)) { Label(number, Type.title); Label(name, Type.small, Ink.soft) }

/** Minutes for each day of a month, or for each month of a year. */
@Composable
private fun Bars(heard: Listening, period: String) {
    val (values, ends) = remember(heard.days, period) {
        when (period.length) {
            7 -> YearMonth.parse(period).let { m -> List(m.lengthOfMonth()) { d -> (heard.days["${m.atDay(d + 1)}"] ?: 0) / 60 } to ("1" to "${m.lengthOfMonth()}") }
            4 -> List(12) { i -> heard.days.filterKeys { it.startsWith("$period-%02d".format(Locale.ROOT, i + 1)) }.values.sum() / 60 } to ("January" to "December")
            else -> emptyList<Int>() to ("" to "")
        }
    }
    val most = values.maxOrNull() ?: 0
    if (values.count { it > 0 } < 2) return
    val color = accent
    val rest = Ink.line
    Column(Modifier.padding(horizontal = 20.dp)) {
        Label("Most: ${spell(most)}", Type.mono, Ink.faint, Modifier.padding(bottom = 6.dp))
        Canvas(Modifier.fillMaxWidth().height(90.dp).semantics { contentDescription = "Listening time, at most ${spell(most)} in one ${if (period.length == 7) "day" else "month"}" }) {
            val step = size.width / values.size
            for ((i, v) in values.withIndex()) {
                val h = if (v == 0) 2.dp.toPx() else (size.height * v / most).coerceAtLeast(4.dp.toPx())
                drawRoundRect(if (v == 0) rest else color, Offset(i * step + 1.dp.toPx(), size.height - h), Size(step - 2.dp.toPx(), h), CornerRadius(2.dp.toPx()))
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 5.dp), horizontalArrangement = Arrangement.SpaceBetween) { Label(ends.first, Type.mono, Ink.faint); Label(ends.second, Type.mono, Ink.faint) }
    }
}

private fun words(r: Recap, period: String) = buildString {
    appendLine("My music, ${if (period == "This month") "this month" else if (period == "All time") "all time" else period}: ${spell(r.minutes)}, ${r.differentSongs} songs, ${r.differentArtists} artists.")
    if (r.artists.isNotEmpty()) { appendLine(); appendLine("Top artists"); r.artists.take(5).forEachIndexed { i, a -> appendLine("${i + 1}. ${a.name}") } }
    if (r.songs.isNotEmpty()) { appendLine(); appendLine("Top songs"); r.songs.take(5).forEachIndexed { i, s -> appendLine("${i + 1}. ${s.title}, ${s.artist}") } }
    append("\nCounted by Lucy")
}
