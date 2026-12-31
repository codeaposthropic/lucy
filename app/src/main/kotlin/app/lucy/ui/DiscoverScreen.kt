package app.lucy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.lucy.R
import app.lucy.core.Track
import kotlinx.coroutines.delay

sealed interface Load<out T> {
    data object Busy : Load<Nothing>
    data class Done<T>(val value: T) : Load<T>
    data class Failed(val offline: Boolean) : Load<Nothing>
}

@Composable
private fun rememberLoad(vararg keys: Any?, retry: Int, load: suspend () -> List<Track>): Load<List<Track>> {
    val state by produceState<Load<List<Track>>>(Load.Busy, *keys, retry) {
        value = Load.Busy
        value = try { Load.Done(load()) } catch (e: java.io.IOException) { Load.Failed(e is java.net.UnknownHostException || e is java.net.ConnectException || e is java.net.SocketTimeoutException) }
        catch (e: kotlinx.serialization.SerializationException) { Load.Failed(false) }
    }
    return state
}

/** What the Internet Archive calls each genre above, where the name differs. */
private val SUBJECTS = mapOf("Hip-Hop/Rap" to "hip hop", "Lo-Fi" to "lo-fi", "Drum & Bass" to "drum and bass", "R&B/Soul" to "soul")

private val GENRES = listOf(null to "All", "Electronic" to "Electronic", "Hip-Hop/Rap" to "Hip-hop", "Lo-Fi" to "Lo-fi", "House" to "House", "Drum & Bass" to "Drum & bass", "Ambient" to "Ambient", "Rock" to "Rock", "Pop" to "Pop", "Jazz" to "Jazz", "R&B/Soul" to "R&B", "Metal" to "Metal")
private val MOODS = listOf("Focus" to "instrumental focus", "Gaming" to "phonk drift", "Late night" to "late night r&b", "Acoustic" to "acoustic indie", "Workout" to "workout rap", "Jazz classics" to "jazz classics")

@Composable
fun DiscoverScreen(padding: PaddingValues) {
    val model = LocalModel.current
    val now by model.now.collectAsState()
    var term by remember { mutableStateOf(model.search) }
    LaunchedEffect(model.search) { delay(450); term = model.search.trim() }
    var retry by remember { mutableIntStateOf(0) }
    var genre by remember { mutableStateOf(GENRES[0]) }
    val searching = term.isNotEmpty()
    val settings by model.settings.collectAsState()
    val only = settings.onlyDownloads
    val free = rememberLoad(term, genre, retry = retry) { if (searching) model.app.catalog.freeSearch(term) else model.app.catalog.freeTrending(genre.first) }
    val archive = rememberLoad(term, genre, "ia", retry = retry) { if (searching) model.app.catalog.archive(term, null) else model.app.catalog.archive(null, genre.first?.let { SUBJECTS[it] ?: it.lowercase() }) }
    val shown = if (only && free is Load.Done) remember(free) { Load.Done(free.value.filter { it.downloadable }) } else free
    val every = if (searching && !only) rememberLoad(term, "i", retry = retry) { model.app.catalog.search(term) } else null

    LazyColumn(contentPadding = padding, modifier = Modifier.fillMaxSize()) {
        item {
            Label("Discover", Type.hero, modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 14.dp))
            Field(model.search, "Song, artist or album", Modifier.padding(horizontal = 20.dp), R.drawable.ic_search, onSubmit = { term = model.search.trim() }) { model.search = it }
            Choices(listOf(false, true), only, { if (it) "Can be downloaded" else "All songs" }, Modifier.padding(top = 12.dp)) { on -> model.app.settings.update { it.copy(onlyDownloads = on) } }
        }
        if (!searching && !only) item { Column { ForYouSection() } }
        item { SectionTitle(if (searching) "Free full songs" else "Free full songs, trending", note = if (only) "From Audius, only where the artist allows downloads. The arrow saves a song for offline." else "From Audius. They play with your EQ, in the background and over games. The arrow downloads a song to your library.") }
        if (!searching) item { Choices(GENRES, genre, { it.second }, Modifier.padding(bottom = 8.dp)) { genre = it } }
        tracks(shown, if (only) "No Audius song here can be downloaded. Look below for more." else "Nothing free matches that. Look below for the official song.", { retry++ }) { t, list ->
            TrackRow(t, now.track?.id == t.id, extra = { OfflineButton(t) }) { model.play(t, list) }
        }
        item { SectionTitle("Free albums to keep", note = "From the Internet Archive. Every song here can be downloaded and plays offline.") }
        tracks(archive, "Nothing in the Internet Archive matches that.", { retry++ }) { t, list ->
            TrackRow(t, now.track?.id == t.id, extra = { OfflineButton(t) }) { model.play(t, list) }
        }
        if (every != null) {
            item { SectionTitle("Every song", note = "Tap for the full song on YouTube, which needs the screen on. EQ 30s plays a clip through your EQ.") }
            tracks(every, "No songs match that.", { retry++ }) { t, list ->
                TrackRow(t, now.track?.id == t.id, extra = { ClipButton(t) }) { model.playVideo(t, list) }
            }
        } else if (!searching && !only) items(MOODS, key = { it.first }) { (name, query) -> MoodShelf(name, query, retry) }
    }
}

private fun LazyListScope.tracks(load: Load<List<Track>>, none: String, retry: () -> Unit, row: @Composable (Track, List<Track>) -> Unit) = when (load) {
    Load.Busy -> item { Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = accent, strokeWidth = 2.5.dp) } }
    is Load.Failed -> item {
        Empty(
            if (load.offline) "You're offline" else "The catalogue did not answer",
            if (load.offline) "Your own music, saved songs and lyrics still work. Discover comes back with the connection." else "Try again in a moment.",
            if (load.offline) R.drawable.ic_wifi_off else R.drawable.ic_circle_alert,
        ) { QuietButton("Try again", R.drawable.ic_refresh_cw, onClick = retry) }
    }
    is Load.Done -> if (load.value.isEmpty()) item { Label(none, Type.body, Ink.soft, Modifier.padding(horizontal = 20.dp, vertical = 14.dp), lines = 3) }
    else items(load.value, key = { it.id }) { row(it, load.value) }
}

@Composable
fun ClipButton(track: Track) {
    val model = LocalModel.current
    Box(Modifier.height(48.dp).clip(RoundedCornerShape(9.dp)).clickable(role = Role.Button, onClickLabel = "Play a 30 second clip through the EQ") { model.playClip(track) }.padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
        Label("EQ 30s", Type.mono, accent, Modifier.clip(RoundedCornerShape(7.dp)).background(Ink.raised).padding(horizontal = 8.dp, vertical = 6.dp))
    }
}

@Composable
fun OfflineButton(track: Track) {
    val model = LocalModel.current
    val progress by model.app.downloads.progress.collectAsState()
    val data by model.library.store.state.collectAsState()
    val saved = remember(data.tracks, track.id) { data.tracks.any { it.id == track.id && it.uri != null } }
    val f = progress[track.id]
    when {
        f != null -> Box(Modifier.clip(RoundedCornerShape(24.dp)).clickable(role = Role.Button, onClickLabel = "Stop saving") { model.app.downloads.cancel(track.id) }.padding(13.dp)) {
            CircularProgressIndicator(progress = { f }, Modifier.width(22.dp).height(22.dp), color = accent, trackColor = Ink.line, strokeWidth = 2.5.dp)
        }
        saved -> Label("Saved", Type.small, accent)
        !track.downloadable -> Label("Stream only", Type.small, Ink.faint)
        else -> IconAction(R.drawable.ic_download, "Download ${track.title}", accent, 19.dp) { model.app.downloads.start(track) }
    }
}

@Composable
private fun MoodShelf(name: String, query: String, retry: Int) {
    val model = LocalModel.current
    val load = rememberLoad(query, retry = retry) { model.app.catalog.search(query, 15) }
    val list = (load as? Load.Done)?.value
    // A shelf that cannot load stays out of the way; the section above already explains why.
    if (load is Load.Failed || list?.isEmpty() == true) return
    Column(Modifier.heightIn(min = 268.dp)) {
        SectionTitle(name)
        LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            items(list.orEmpty(), key = { it.id }) { t ->
                Column(Modifier.width(138.dp)) {
                    Column(Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClickLabel = "Play the full song on YouTube") { model.playVideo(t, list!!) }) {
                        Cover(t, Modifier.fillMaxWidth())
                        Label(t.title, Type.row, modifier = Modifier.padding(top = 8.dp))
                        Label(t.artist, Type.small, Ink.soft)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        ClipButton(t)
                        IconAction(R.drawable.ic_ellipsis_vertical, "More for ${t.title}", Ink.faint, 18.dp) { model.sheet = Sheet.TrackMenu(t) }
                    }
                }
            }
        }
    }
}
