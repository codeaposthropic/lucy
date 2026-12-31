package app.lucy.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.lucy.R
import app.lucy.core.Artist
import app.lucy.core.ArtistPage
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch

/** An artist, label or channel: all songs, all uploads, and who sounds like them. */
@Composable
fun ArtistScreen(artist: Artist, padding: PaddingValues) {
    val model = LocalModel.current
    val now by model.now.collectAsState()
    val scope = rememberCoroutineScope()
    val back = { model.artists = model.artists.dropLast(1) }
    BackHandler { back() }
    var retry by remember { mutableIntStateOf(0) }
    val load = rememberLoad(artist.id, retry = retry) { model.app.catalog.artist(artist) }
    var longer by remember(artist.id) { mutableStateOf<ArtistPage?>(null) }
    var loading by remember(artist.id) { mutableStateOf(false) }
    var all by remember(artist.id) { mutableStateOf(false) }
    val page = longer ?: (load as? Load.Done)?.value
    val songs = page?.songs.orEmpty()
    val videos = page?.videos.orEmpty()

    LazyColumn(contentPadding = padding, modifier = Modifier.fillMaxSize()) {
        item {
            Row(Modifier.padding(horizontal = 6.dp, vertical = 4.dp)) { IconAction(R.drawable.ic_chevron_left, "Back") { back() } }
            Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Portrait(page?.artist ?: artist, 96.dp)
                Column(Modifier.padding(start = 16.dp)) {
                    Label(artist.name, Type.hero.copy(fontSize = Type.title.fontSize * 1.15f, lineHeight = Type.hero.lineHeight * 0.85f), lines = 3)
                    Label((page?.artist ?: artist).note, Type.body, Ink.soft, Modifier.padding(top = 4.dp), lines = 2)
                }
            }
        }
        if (page == null) waiting(load) { retry++ }
        else {
            if (songs.isEmpty() && videos.isEmpty()) item { Label("Nothing to play here yet.", Type.body, Ink.soft, Modifier.padding(20.dp)) }
            if (songs.isNotEmpty()) {
                item { SectionTitle("Songs", note = PLAYS_IN_YOUTUBE) }
                items(if (all) songs else songs.take(FIRST), key = { it.id }) { t -> TrackRow(t, now.track?.id == t.id) { model.playVideo(t, songs) } }
                if (!all && songs.size > FIRST) item { ShowAll("Show all ${songs.size} songs") { all = true } }
            }
            if (page.similar.isNotEmpty()) item { SectionTitle("Similar artists"); Artists(page.similar) }
            if (videos.isNotEmpty()) {
                item { SectionTitle("Newest uploads", note = "Everything on their YouTube channel that isn't in the songs above.".takeIf { songs.isNotEmpty() } ?: PLAYS_IN_YOUTUBE) }
                items(videos, key = { it.id }) { t -> TrackRow(t, now.track?.id == t.id) { model.playVideo(t, videos) } }
            }
            if (page.more != null) item {
                ShowAll(if (loading) "Loading…" else "Show more uploads") {
                    if (!loading) {
                        loading = true
                        scope.launch {
                            try { longer = model.app.catalog.moreUploads(page) } catch (_: java.io.IOException) { model.app.message("YouTube didn't answer. Try again in a moment.") }
                            catch (_: kotlinx.serialization.SerializationException) { model.app.message("YouTube didn't answer. Try again in a moment.") }
                            loading = false
                        }
                    }
                }
            }
        }
    }
}

const val PLAYS_IN_YOUTUBE = "Full songs from YouTube. Keep the screen on."

@Composable
fun ShowAll(text: String, onClick: () -> Unit) = Box(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) { QuietButton(text, onClick = onClick) }

/** Round pictures to slide through. A tap opens the page. */
@Composable
fun Artists(list: List<Artist>) {
    val model = LocalModel.current
    LazyRow(contentPadding = PaddingValues(horizontal = 12.dp)) {
        items(list, key = { it.id }) { a ->
            Column(
                Modifier.width(134.dp).clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClickLabel = "Open") { model.open(a) }.padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Portrait(a, 96.dp)
                Label(a.name, Type.row.copy(textAlign = TextAlign.Center), modifier = Modifier.padding(top = 6.dp), lines = 2)
                if (a.note.isNotEmpty()) Label(a.note.replace(" monthly audience", " listeners"), Type.small.copy(textAlign = TextAlign.Center), Ink.soft, lines = 2)
            }
        }
    }
}

@Composable
private fun Portrait(artist: Artist, size: Dp) = Box(Modifier.size(size).clip(CircleShape).background(Ink.raised), contentAlignment = Alignment.Center) {
    Glyph(R.drawable.ic_music, Ink.faint, size / 3)
    if (artist.art != null) AsyncImage(artist.art, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
}
