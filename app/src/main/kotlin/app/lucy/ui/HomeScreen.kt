package app.lucy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.lucy.R
import app.lucy.core.Album
import app.lucy.core.LibraryFilter
import app.lucy.core.filterTracks
import app.lucy.core.Track
import app.lucy.core.fill
import app.lucy.core.groupAlbums
import app.lucy.core.groupArtists
import app.lucy.data.LibraryData
import app.lucy.data.Pin
import app.lucy.data.PinKind
import app.lucy.data.CoverPhase
import app.lucy.data.CoverStatus

@Composable
fun HomeScreen(padding: PaddingValues) {
    val model = LocalModel.current
    val data by model.library.store.state.collectAsState()
    val now by model.now.collectAsState()
    val settings by model.settings.collectAsState()
    val demos = remember(data.demoLikes) { model.library.demoTracks(data) }
    val albums = remember(data.tracks) { groupAlbums(data.tracks.filter { it.uri != null }).sortedByDescending { a -> a.tracks.maxOf { it.addedAt } }.take(12) }
    val pins = remember(data) { shownPins(data, model) }
    val day by model.app.mixes.store.state.collectAsState()
    val mixes = remember(day, data.tracks) { day.mixes.filter { m -> m.trackIds.count { model.library.find(it) != null } >= 5 } }
    val moods by model.app.listener.albums.collectAsState()
    val listening by model.app.listener.left.collectAsState()
    var query by remember { mutableStateOf("") }
    LazyColumn(contentPadding = padding, modifier = Modifier.fillMaxSize()) {
        item {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Label("Lucy", Type.hero, modifier = Modifier.weight(1f))
                Row(Modifier.height(44.dp).clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClickLabel = "Choose output profile") { model.sheet = Sheet.Devices }.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Glyph(profileIcon(settings.activeProfile), accent, 17.dp)
                    Spacer(Modifier.width(8.dp))
                    Label(settings.profile.name, Type.small, Ink.soft)
                }
            }
        }
        item {
            Field(query, "Find any song, artist or album", Modifier.padding(horizontal = 20.dp), R.drawable.ic_search, onSubmit = {
                if (query.isNotBlank()) { model.search = query.trim(); model.tab = Tab.DISCOVER; query = "" }
            }) { query = it }
        }
        item { ImportCard(Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp)) }
        item { CoverCard(Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp)) }
        if (data.tracks.none { it.uri != null }) item {
            Column(Modifier.padding(horizontal = 20.dp).padding(top = 30.dp)) {
                Label("Bring your music in", Type.title)
                Label("Lucy plays the files already on this phone. Nothing is uploaded, and it all works without internet.", Type.body, Ink.soft, Modifier.padding(top = 6.dp, bottom = 16.dp), lines = 4)
                AddMusicButtons()
            }
        }
        if (pins.isNotEmpty()) {
            item { SectionTitle("Pinned") }
            item { Shelf(pins, { it.pin.toString() }) { p -> Tile(p.name, p.note, p.cover) { model.open(p.page) } } }
        }
        if (moods.isNotEmpty() || listening > 0) {
            item { SectionTitle("Your music by mood", note = if (listening == 0) "Albums Lucy made from the songs on this phone." else "Lucy listens to your songs to fill these albums. ${if (listening == 1) "1 song" else "$listening songs"} to go.") }
            if (moods.isNotEmpty()) item { Shelf(moods, { it.mood }) { m -> Tile(m.mood.title, "${m.tracks.size} songs", m.cover) { model.open(Detail.OfMood(m.mood)) } } }
        }
        if (mixes.isNotEmpty()) {
            item { SectionTitle("Made for today", note = "From your own songs. New every day, also without internet.") }
            item { Shelf(mixes, { it.id }) { m -> Tile(m.name, m.note, m.trackIds.firstNotNullOfOrNull(model.library::find)) { model.open(Detail.OfMix(m.id)) } } }
        }
        if (data.tracks.isNotEmpty()) item { ListeningCard(Modifier.padding(start = 20.dp, end = 20.dp, top = 22.dp)) }
        if (albums.isNotEmpty()) {
            item { SectionTitle("Recently added") }
            item { AlbumShelf(albums) }
        }
        val counts = listOf(LibraryFilter.LOSSLESS to "FLAC & lossless", LibraryFilter.HIRES to "24-bit hi-res", LibraryFilter.LIKED to "Favorites")
        if (data.tracks.isNotEmpty()) {
            item { SectionTitle("Collections") }
            items(counts) { (kind, name) ->
                val n = remember(data, kind) { filterTracks(data.tracks, kind, "").size }
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button) { model.open(Detail.Smart(kind)) }.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Label(name, Type.row, modifier = Modifier.weight(1f))
                    Label("$n", Type.mono, Ink.faint)
                    Glyph(R.drawable.ic_chevron_right, Ink.faint, 18.dp, Modifier.padding(start = 10.dp))
                }
            }
        }
        item { SectionTitle("Demo songs", note = "Made on your phone, in 24-bit, with synced lyrics. Good for trying the EQ.") }
        items(demos, key = { it.id }) { t -> TrackRow(t, now.track?.id == t.id) { model.play(t, demos) } }
    }
}

private class Pinned(val pin: Pin, val name: String, val note: String, val cover: Track?, val page: Detail)

/** What is pinned, newest first. A pin whose album or artist is gone right now is skipped, not forgotten. */
private fun shownPins(data: LibraryData, model: LucyModel): List<Pinned> {
    if (data.pins.isEmpty()) return emptyList()
    val albums by lazy { groupAlbums(data.tracks).associateBy { it.key } }
    val artists by lazy { groupArtists(data.tracks).associateBy { it.key } }
    return data.pins.asReversed().mapNotNull { p ->
        when (p.kind) {
            PinKind.PLAYLIST -> data.playlists.firstOrNull { it.id == p.key }?.let { Pinned(p, it.name, "Playlist", it.trackIds.firstNotNullOfOrNull(model.library::find), Detail.OfPlaylist(it.id)) }
            PinKind.SMART -> data.smart.firstOrNull { it.id == p.key }?.let { Pinned(p, it.name, "Smart playlist", it.fill(data.tracks, model.app.listening.value, System.currentTimeMillis()).firstOrNull(), Detail.OfRules(it.id)) }
            PinKind.ALBUM -> albums[p.key]?.let { Pinned(p, it.title, it.artist, it.tracks[0], Detail.OfAlbum(it.key)) }
            PinKind.ARTIST -> artists[p.key]?.let { Pinned(p, it.name, "Artist", it.tracks[0], Detail.OfArtist(it.key)) }
        }
    }
}

@Composable
private fun <T> Shelf(list: List<T>, key: (T) -> Any, tile: @Composable (T) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) { items(list, key = key) { tile(it) } }
}

@Composable
private fun Tile(name: String, note: String, cover: Track?, onClick: () -> Unit) {
    Column(Modifier.width(124.dp).clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = onClick)) {
        Cover(cover, Modifier.fillMaxWidth())
        Label(name, Type.row, modifier = Modifier.padding(top = 8.dp))
        Label(note, Type.small, Ink.soft, lines = 2)
    }
}

/** Leads to the listening stats. Around New Year it is about the whole year. */
@Composable
private fun ListeningCard(modifier: Modifier) {
    val model = LocalModel.current
    val heard by model.app.listening.state.collectAsState()
    val today = java.time.LocalDate.now()
    val year = if (today.monthValue == 1) today.year - 1 else today.year
    val recap = (today.monthValue == 12 || today.monthValue == 1) && heard.months.keys.any { it.startsWith("$year") }
    val month = today.toString().take(7)
    val minutes = heard.days.filterKeys { it.startsWith(month) }.values.sum() / 60
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink.surface).clickable(role = Role.Button) { model.open(Detail.Stats) }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(if (recap) R.drawable.ic_sparkles else R.drawable.ic_chart_column, accent)
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Label(if (recap) "Your $year in music" else "Your listening", Type.row)
            Label(if (minutes == 0) "Top songs and artists, counted on this phone" else "${spell(minutes)} this month", Type.small, Ink.soft, lines = 2)
        }
        Glyph(R.drawable.ic_chevron_right, Ink.faint, 18.dp)
    }
}

@Composable
fun AlbumShelf(albums: List<Album>) {
    val model = LocalModel.current
    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        items(albums, key = { it.key }) { a ->
            Column(Modifier.width(138.dp).clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) { model.open(a) }) {
                Cover(a.tracks[0], Modifier.fillMaxWidth())
                Label(a.title, Type.row, modifier = Modifier.padding(top = 8.dp))
                Label(a.artist, Type.small, Ink.soft)
            }
        }
    }
}

@Composable
fun ImportCard(modifier: Modifier = Modifier) {
    val model = LocalModel.current
    val progress by model.app.importer.progress.collectAsState()
    val p = progress ?: return
    var details by remember { mutableStateOf(false) }
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink.surface).padding(start = 16.dp, top = 6.dp, end = 4.dp, bottom = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Label(if (p.running) (if (p.automatic) "Adding new songs" else "Importing music") else if (p.total == 0) "No music found there" else if (p.added > 0) "Added ${p.added} ${if (p.added == 1) "song" else "songs"}" else "Nothing new", Type.row)
                if (p.running) Label(p.current, Type.small, Ink.faint)
            }
            if (p.running) Label("${p.done}/${p.total}", Type.mono, Ink.soft)
            IconAction(R.drawable.ic_x, if (p.running) "Stop import" else "Dismiss", Ink.soft, 18.dp) { if (p.running) model.app.importer.cancel() else model.app.importer.dismiss() }
        }
        if (p.running) Box(Modifier.fillMaxWidth().padding(end = 12.dp, top = 4.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(Ink.line)) {
            Box(Modifier.fillMaxWidth(if (p.total > 0) p.done.toFloat() / p.total else 0f).height(3.dp).background(accent))
        }
        val notes = listOfNotNull(
            p.duplicates.takeIf { it > 0 }?.let { "$it already here" },
            p.rejected.size.takeIf { it > 0 }?.let { "$it refused" },
            p.playlist?.let { "Playlist \"$it\" is ready" },
        )
        if (notes.isNotEmpty()) Label(notes.joinToString("  ·  "), Type.small, Ink.soft, Modifier.padding(top = 8.dp), lines = 2)
        if (p.rejected.isNotEmpty()) {
            Box(Modifier.heightIn(min = 40.dp).clickable(role = Role.Button) { details = !details }, contentAlignment = Alignment.CenterStart) { Label(if (details) "Hide details" else "Why?", Type.small, accent) }
            if (details) p.rejected.take(20).forEach { (name, why) -> Label("$name: $why", Type.small, Ink.faint, Modifier.padding(end = 12.dp, bottom = 4.dp), lines = 2) }
        }
    }
}

/** Covers being found on YouTube. Nothing shows when there is nothing to say. */
@Composable
fun CoverCard(modifier: Modifier = Modifier) {
    val model = LocalModel.current
    val covers = model.app.covers
    val s by covers.status.collectAsState()
    if (s.hidden) return
    val (title, note) = when (s.phase) {
        CoverPhase.LOOKING -> "Finding covers and names" to s.current
        CoverPhase.NEEDS_WIFI -> "Covers for ${songs(s.left)}" to "Lucy gets them from YouTube Music once you're on Wi-Fi."
        CoverPhase.TROUBLE -> (if (s.refusal != null) "YouTube wants a break" else "YouTube isn't answering") to "${songs(s.left)} still to do. ${again(s)}"
        CoverPhase.IDLE -> if (s.found + s.missed == 0) return else
            (if (s.found == 0) "No covers found" else if (s.found == 1) "Added 1 cover" else "Added ${s.found} covers") to
                if (s.missed == 0) "From YouTube, saved on this phone." else "${songs(s.missed)} had no clear match. Pick one with Change cover in the song's menu."
        CoverPhase.OFFLINE, CoverPhase.PAUSED, CoverPhase.OFF -> return
    }
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink.surface).padding(start = 16.dp, top = 8.dp, end = 4.dp, bottom = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Label(title, Type.row)
                Label(note, Type.small, Ink.soft, lines = if (s.phase == CoverPhase.LOOKING) 1 else 3)
            }
            if (s.phase == CoverPhase.LOOKING) Label("${s.left} left", Type.mono, Ink.soft)
            IconAction(R.drawable.ic_x, if (s.phase == CoverPhase.LOOKING) "Stop finding covers" else "Dismiss", Ink.soft, 18.dp) { if (s.phase == CoverPhase.LOOKING) covers.pause() else covers.dismiss() }
        }
        when (s.phase) {
            CoverPhase.NEEDS_WIFI -> QuietButton("Use mobile data", R.drawable.ic_image, Modifier.padding(top = 8.dp, bottom = 4.dp)) { model.app.settings.update { it.copy(coversOnMobile = true) } }
            CoverPhase.TROUBLE -> QuietButton("Try again", R.drawable.ic_refresh_cw, Modifier.padding(top = 8.dp, bottom = 4.dp)) { covers.resume() }
            else -> {}
        }
    }
}

/** Why the search stands still and when it goes on. */
fun again(s: CoverStatus) = s.refusal?.let { "Lucy asked a lot, so she goes on by herself around ${java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(it.until))}." } ?: "Lucy tries again in a few minutes."

fun songs(n: Int) = if (n == 1) "1 song" else "$n songs"
