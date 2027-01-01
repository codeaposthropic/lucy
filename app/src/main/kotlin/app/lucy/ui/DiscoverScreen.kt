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
import androidx.compose.foundation.lazy.rememberLazyListState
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
import app.lucy.core.Artist
import app.lucy.core.Found
import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.core.names
import app.lucy.core.normalise
import app.lucy.core.seedArtists
import kotlinx.coroutines.delay
import kotlin.random.Random

sealed interface Load<out T> {
    data object Busy : Load<Nothing>
    data class Done<T>(val value: T) : Load<T>
    data class Failed(val offline: Boolean) : Load<Nothing>
}

@Composable
fun <T> rememberLoad(vararg keys: Any?, retry: Int, load: suspend () -> T): Load<T> {
    val state by produceState<Load<T>>(Load.Busy, *keys, retry) {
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

/** Channels that release or present other people's songs, so there is always someone new on them. A picture that YouTube has replaced leaves the plain icon. */
private val CHANNELS = listOf(
    channel("UC5nc_ZtjKW1htCVZVRxlQAQ", "MrSuicideSheep", "7sMIH26nZxRM29-g9iU7IZzkk3Djn_0Jvo5frzDYxXCnKVnHdZps_grnOYKIe4nmw8TgLCrq"),
    channel("UCXIyz409s7bNWVcM-vjfdVA", "Majestic Casual", "ytc/AIdro_kaW-MrcfuvaMH-iGFpMT0FVXgysZY0WXxwn8jZgBOPn_g"),
    channel("UC3ifTl5zKiCAhHIBQYcaTeg", "Proximity", "ytc/AIdro_kcQPB7ka4MQiCFfULY1qzBM1Iee_Kx1tWk8ApSjf76Ih4"),
    channel("UCa10nxShhzNrCE1o2ZOPztg", "Trap Nation", "B9PvKoXIC5DaigXMDusTLIJqJECcsbAZV_5n4krUMGyJQAPVLE-bHwtTGuz7Uo7eBIVo5Mgjlnc"),
    channel("UCMOgdURr7d8pOVlc-alkfRg", "xKito Music", "0CX-1soxfDqhy9B8ObXdJk987z9Hqm6nAO_sy2Pkmg68mBuUdYEkjVCyB56W_FvWdHP_q8cY4Js"),
    channel("UC_aEa8K-EOJ3D6gOs7HcyNg", "NoCopyrightSounds", "opGwWu2ScRBy-OA81LIzKwSatxlVKjjNyAdt4fWh4LoLzldx05Sdf3OGQz0Fz78ziZ9RLP4"),
    channel("UCJ6td3C9QlPO9O_J5dF4ZzA", "Monstercat Uncaged", "XFAQh_PT_X048iI_c_BXDgdVKARQvDjG-frYq0NHco5WpJrcvNtPoE58vEjQZE3AiezJY66U"),
    channel("UCOxqgCwgOqC2lMqC5PYz_Dg", "Chillhop Music", "5sz00tGeNdll17IqVECF7s7shUzz0nlirAK86WgY0yz7-4t2S51_XMvjM7HaJfdwNlM6rm_Hrg"),
    channel("UC3I2GFN_F8WudD_2jUZbojA", "KEXP", "cl8yKGTNMIspmtTvc0UJIiFzn3b0jH-eOlSBwd4ODVbXNkxUEZ-7JVlCZi2DRPw8qtIDv-jN2Gg"),
)

private fun channel(id: String, name: String, picture: String) = Artist(id, name, art = "https://yt3.googleusercontent.com/$picture=s400-c")

@Composable
fun DiscoverScreen(padding: PaddingValues) {
    val model = LocalModel.current
    val list = rememberLazyListState()
    val now by model.now.collectAsState()
    var term by remember { mutableStateOf(model.search.trim()) }
    LaunchedEffect(model.search) { delay(450); if (term != model.search.trim()) { term = model.search.trim(); model.unfolded = emptySet() } }
    var retry by remember { mutableIntStateOf(0) }
    var genre by remember { mutableStateOf(GENRES[0]) }
    val searching = term.isNotEmpty()
    val settings by model.settings.collectAsState()
    val only = settings.onlyDownloads
    // YouTube has to stay on the screen, so its songs step aside for either filter.
    val some = only || settings.onlyBackground
    // The free catalogues answer a search with anything that sounds a little like it, so only real matches stay.
    fun List<Track>.matching() = if (searching) filter { names(term, it) } else this
    val free = rememberLoad(term, genre, only, retry = retry) { (if (only) model.app.catalog.freeToKeep(term.ifEmpty { null }, genre.first) else if (searching) model.app.catalog.freeSearch(term) else model.app.catalog.freeTrending(genre.first)).matching() }
    val archive = rememberLoad(term, genre, "ia", retry = retry) { (if (searching) model.app.catalog.archive(term, null) else model.app.catalog.archive(null, genre.first?.let { SUBJECTS[it] ?: it.lowercase() })).matching() }
    val found = if (searching && !some) rememberLoad(term, "f", retry = retry) { model.app.catalog.find(term) } else null
    val explore = !searching && !some
    val fresh = if (explore) rememberExplore(retry) else null

    // Everything above stays, so going back from a page finds the search as it was.
    model.artists.lastOrNull()?.let { return ArtistScreen(it, padding) }
    LazyColumn(state = list, contentPadding = padding, modifier = Modifier.fillMaxSize()) {
        item {
            Label("Discover", Type.hero, modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 14.dp))
            Field(model.search, "Artist, song, label or channel", Modifier.padding(horizontal = 20.dp), R.drawable.ic_search, onSubmit = { term = model.search.trim() }) { model.search = it }
            Choices(listOf("All songs", "Plays in background", "Can be downloaded"), if (only) "Can be downloaded" else if (some) "Plays in background" else "All songs", { it }, Modifier.padding(top = 12.dp)) { on ->
                model.app.settings.update { it.copy(onlyDownloads = on == "Can be downloaded", onlyBackground = on == "Plays in background") }
            }
        }
        if (found != null) results(found, term, now.track?.id, model) { retry++ }
        if (fresh != null) {
            val (artists, songs) = fresh
            if (artists.isNotEmpty()) item { SectionTitle("New artists for you", note = "People who play the artists in your library also play these."); Artists(artists) }
            item { SectionTitle("Channels that find new artists", note = "Labels and channels that release songs by many different artists."); Artists(CHANNELS) }
            if (songs.isNotEmpty()) item { Column { Shelf("Just released there", null, songs) } }
            item { Column { ForYouSection() } }
            items(MOODS, key = { it.first }) { (name, query) -> MoodShelf(name, query, retry) }
        }
        // In a search for everything these are extras. They only show up when they have the song.
        val extra = searching && !some
        if (!extra || (free as? Load.Done)?.value?.isNotEmpty() == true) {
            item { SectionTitle(if (searching || some) "Free full songs" else "Free full songs, trending", note = if (only) "From Audius, only where the artist allows downloads. The arrow saves a song for offline." else "From Audius. They play with your EQ, in the background and over games. The arrow downloads a song to your library.") }
            if (!searching) item { Choices(GENRES, genre, { it.second }, Modifier.padding(bottom = 8.dp)) { genre = it } }
            tracks(free, if (only) "No Audius song here can be downloaded." else "Audius has no song like that.", { retry++ }) { t, all ->
                TrackRow(t, now.track?.id == t.id, extra = { OfflineButton(t) }, background = true) { model.play(t, all) }
            }
        }
        // Most known songs can't be downloaded, so with this filter a search for one comes up empty.
        if (searching && some) item {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Label(if (only) "Only songs that can be downloaded are shown, and most well-known songs can't be." else "Only songs that play in the background are shown. Most well-known songs are on YouTube, which has to stay on the screen.", Type.body, Ink.soft, lines = 3)
                QuietButton("Search all songs", R.drawable.ic_search) { model.app.settings.update { it.copy(onlyDownloads = false, onlyBackground = false) } }
            }
        }
        if (!extra || (archive as? Load.Done)?.value?.isNotEmpty() == true) {
            item { SectionTitle("Free albums to keep", note = "From the Internet Archive. Every song here can be downloaded and plays offline.") }
            tracks(archive, "Nothing in the Internet Archive matches that.", { retry++ }) { t, all ->
                TrackRow(t, now.track?.id == t.id, extra = { OfflineButton(t) }, background = true) { model.play(t, all) }
            }
        }
    }
}

/** How many songs a search shows before the rest is asked for. */
const val FIRST = 8

private fun LazyListScope.results(load: Load<Found>, term: String, playing: String?, model: LucyModel, retry: () -> Unit) {
    val found = (load as? Load.Done)?.value ?: return waiting(load, retry)
    if (found.isEmpty) return item { Empty("Nothing found for \u201c$term\u201d", "Check the spelling, or try only the artist or only the song.", R.drawable.ic_search) }
    if (!found.fits(term)) item { Label("Nothing is called \u201c$term\u201d. These are YouTube's closest guesses.", Type.body, Ink.soft, Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp), lines = 3) }
    if (found.artists.isNotEmpty()) item { SectionTitle("Artists and channels"); Artists(found.artists) }
    val songs: LazyListScope.() -> Unit = { section("Songs", found.songs, playing, model) }
    val videos: LazyListScope.() -> Unit = { section("Videos on YouTube", found.videos, playing, model) }
    // When only an upload has the typed name, it is what was meant.
    if (found.songs.none { names(term, it) } && found.videos.any { names(term, it) }) { videos(); songs() } else { songs(); videos() }
}

private fun LazyListScope.section(name: String, all: List<Track>, playing: String?, model: LucyModel) {
    if (all.isEmpty()) return
    val open = name in model.unfolded
    item { SectionTitle(name, note = PLAYS_IN_YOUTUBE + if (all.any { it.previewUrl != null }) " EQ 30s plays a clip through your EQ." else "") }
    items(if (open) all else all.take(FIRST), key = { it.id }) { t -> TrackRow(t, playing == t.id, extra = { if (t.previewUrl != null) ClipButton(t) }) { model.playVideo(t, all) } }
    if (!open && all.size > FIRST) item { ShowAll("Show all ${all.size}") { model.unfolded += name } }
}

/** New artists close to the library, and new songs from a few channels. Both change from day to day. */
@Composable
private fun rememberExplore(retry: Int): Pair<List<Artist>, List<Track>> {
    val model = LocalModel.current
    val data by model.library.store.state.collectAsState()
    val day = System.currentTimeMillis() / 86_400_000
    val seeds = remember(day, data.tracks.isEmpty()) {
        val own = data.tracks.filter { it.kind == TrackKind.LOCAL }
        seedArtists(own.sortedByDescending { it.liked }, 12).shuffled(Random(day)).take(4)
    }
    val artists = rememberLoad(seeds, retry = retry) {
        if (seeds.isEmpty()) emptyList() else model.app.catalog.newArtists(seeds, data.tracks.mapTo(HashSet()) { normalise(it.artist) })
    }
    val songs = rememberLoad(day, retry = retry) { model.app.catalog.freshFrom(CHANNELS.shuffled(Random(day)).take(4)) }
    return (artists as? Load.Done)?.value.orEmpty() to (songs as? Load.Done)?.value.orEmpty()
}

private fun LazyListScope.tracks(load: Load<List<Track>>, none: String, retry: () -> Unit, row: @Composable (Track, List<Track>) -> Unit) {
    if (load !is Load.Done) return waiting(load, retry)
    if (load.value.isEmpty()) item { Label(none, Type.body, Ink.soft, Modifier.padding(horizontal = 20.dp, vertical = 14.dp), lines = 3) }
    else items(load.value, key = { it.id }) { row(it, load.value) }
}

fun LazyListScope.waiting(load: Load<*>, retry: () -> Unit) = when (load) {
    Load.Busy -> item { Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = accent, strokeWidth = 2.5.dp) } }
    is Load.Failed -> item {
        Empty(
            if (load.offline) "You're offline" else "The catalogue did not answer",
            if (load.offline) "Your own music, saved songs and lyrics still work. Discover comes back with the connection." else "Try again in a moment.",
            if (load.offline) R.drawable.ic_wifi_off else R.drawable.ic_circle_alert,
        ) { QuietButton("Try again", R.drawable.ic_refresh_cw, onClick = retry) }
    }
    is Load.Done -> {}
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
