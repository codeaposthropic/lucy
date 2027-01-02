package app.lucy.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.lucy.R
import app.lucy.core.LibraryFilter
import app.lucy.core.Group
import app.lucy.core.Track
import app.lucy.core.fill
import app.lucy.core.fold
import app.lucy.core.groupArtists
import app.lucy.core.groupFolders
import app.lucy.core.groupGenres
import app.lucy.core.TrackKind
import app.lucy.core.byLetter
import app.lucy.core.filterTracks
import app.lucy.core.isFull
import app.lucy.core.groupAlbums
import app.lucy.core.toM3u8
import app.lucy.data.Importer
import app.lucy.data.Pin
import app.lucy.data.PinKind
import kotlin.math.roundToInt

@Composable
fun AddMusicButtons() {
    val model = LocalModel.current
    var playlist by rememberSaveable { mutableStateOf(false) }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let { uri -> model.sheet = null; model.app.importer.folder(uri, playlist) } }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) { model.sheet = null; model.app.importer.files(it) } }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) { model.sheet = null; model.app.importer.phone() } else model.app.message("Without that permission Lucy can't list your music. Import a folder instead.")
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        MainButton("Find music on this phone", R.drawable.ic_smartphone, Modifier.fillMaxWidth()) {
            permission.launch(Importer.PERMISSION)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            QuietButton("Import folder", R.drawable.ic_folder_plus, Modifier.weight(1f)) { folder.ask(model, null) }
            QuietButton("Pick files", R.drawable.ic_file_music, Modifier.weight(1f)) { files.ask(model, arrayOf("audio/*", "application/ogg")) }
        }
        SwitchRowInset("Make a playlist from the folder", playlist) { playlist = it }
    }
}

@Composable
private fun SwitchRowInset(text: String, on: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Checkbox) { change(!on) }, verticalAlignment = Alignment.CenterVertically) {
        Label(text, Type.body, Ink.soft, Modifier.weight(1f))
        androidx.compose.material3.Checkbox(on, null, Modifier.padding(end = 4.dp))
    }
}

private enum class View(val label: String) { SONGS("Songs"), PLAYLISTS("Playlists"), ALBUMS("Albums"), ARTISTS("Artists"), GENRES("Genres"), FOLDERS("Folders") }

@Composable
fun LibraryScreen(padding: PaddingValues) {
    val model = LocalModel.current
    // Each page remembers how far it was scrolled while another one lies on top of it.
    val pages = rememberSaveableStateHolder()
    val under = model.details.toString()
    LaunchedEffect(under) { model.stopPicking() }
    pages.SaveableStateProvider(under) {
        when (val d = model.detail) {
            is Detail.OfAlbum -> AlbumDetail(d.key, padding)
            is Detail.OfPlaylist -> PlaylistDetail(d.id, padding)
            is Detail.Smart -> SmartDetail(d.kind, padding)
            is Detail.OfMix -> MixDetail(d.id, padding)
            is Detail.OfMood -> MoodDetail(d.mood, padding)
            is Detail.OfRules -> RulesDetail(d.id, padding)
            is Detail.OfArtist -> ArtistDetail(d.key, padding)
            is Detail.OfGenre -> GroupDetail(d.key, "Genre", ::groupGenres, padding)
            is Detail.OfFolder -> GroupDetail(d.key, d.key.ifEmpty { "Folder" }, ::groupFolders, padding)
            Detail.Stats -> StatsScreen(padding)
            null -> LibraryRoot(padding)
        }
    }
}

@Composable
private fun LibraryRoot(padding: PaddingValues) {
    val model = LocalModel.current
    val data by model.library.store.state.collectAsState()
    val now by model.now.collectAsState()
    var view by rememberSaveable { mutableStateOf(View.SONGS) }
    var filter by rememberSaveable { mutableStateOf(LibraryFilter.ALL) }
    var query by rememberSaveable { mutableStateOf("") }
    val songs = remember(data.tracks, filter, query) { byLetter(filterTracks(data.tracks, filter, query)) }
    val shown = songs.tracks
    val list = rememberLazyListState()
    // A list that fits on a screen or two has nothing to jump through.
    val letters = view == View.SONGS && shown.size >= 15
    val side = if (letters) LetterBarWidth - 4.dp else 0.dp
    val albums = remember(data.tracks, query, view) { if (view == View.ALBUMS) groupAlbums(filterTracks(data.tracks, LibraryFilter.ALL, query)) else emptyList() }
    val groups = remember(data.tracks, query, view) {
        val words = fold(query)
        when (view) {
            View.ARTISTS -> groupArtists(filterTracks(data.tracks, LibraryFilter.ALL, query))
            View.GENRES -> groupGenres(data.tracks).filter { words in fold(it.name) }
            View.FOLDERS -> groupFolders(data.tracks).filter { words in fold(it.key) }
            else -> emptyList()
        }
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(state = list, contentPadding = padding, modifier = Modifier.fillMaxSize()) {
            item {
                Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Label("Library", Type.hero, modifier = Modifier.weight(1f))
                    IconAction(R.drawable.ic_plus, "Add music", accent) { model.sheet = Sheet.AddMusic }
                }
            }
            item { ImportCard(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 14.dp)) }
            item { DuplicateCard(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 14.dp)) }
            if (data.tracks.any { it.kind == TrackKind.LOCAL }) item { NewSongsCard(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 14.dp)) }
            item { CoverCard(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 14.dp)) }
            if (data.tracks.isEmpty() && data.playlists.isEmpty()) {
                item { Empty("No music here yet", "Import a folder, or save songs from Discover.", R.drawable.ic_library) { AddMusicButtons() } }
                return@LazyColumn
            }
            item {
                Field(query, "Search your library", Modifier.padding(horizontal = 20.dp), R.drawable.ic_search) { query = it }
                Choices(View.entries, view, { it.label }, Modifier.padding(top = 12.dp, end = side)) { view = it }
            }
            when (view) {
                View.SONGS -> {
                    item { Choices(listOf(LibraryFilter.ALL, LibraryFilter.LOSSLESS, LibraryFilter.IMPORTED, LibraryFilter.DOWNLOADED, LibraryFilter.LIKED), filter, { it.label }, Modifier.padding(top = 8.dp, end = side)) { filter = it } }
                    item { ListActions(shown, Modifier.padding(end = side)) }
                    if (shown.isEmpty()) item { Label("No songs match.", Type.body, Ink.soft, Modifier.padding(20.dp)) }
                    items(shown, key = { it.id }) { t -> TrackRow(t, now.track?.id == t.id, Modifier.padding(end = side)) { model.play(t, shown) } }
                }
                View.ALBUMS -> {
                    item { Spacer(Modifier.height(10.dp)) }
                    items(albums, key = { it.key }) { a ->
                        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { model.open(a) }.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Cover(a.tracks[0], Modifier.size(62.dp), 7.dp)
                            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                                Label(a.title, Type.row)
                                Label(a.artist, Type.small, Ink.soft)
                                Label("${songs(a.tracks.size)}${a.year?.let { "  $it" } ?: ""}", Type.mono, Ink.faint, Modifier.padding(top = 2.dp))
                            }
                            if (Pin(PinKind.ALBUM, a.key) in data.pins) Glyph(R.drawable.ic_pin, accent, 16.dp)
                        }
                    }
                }
                View.PLAYLISTS -> {
                    item {
                        NewPlaylist(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp))
                        QuietButton("New smart playlist", R.drawable.ic_sparkles, Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) { model.sheet = Sheet.Rules(null) }
                    }
                    items(data.smart.filter { fold(query) in fold(it.name) }, key = { it.id }) { p ->
                        val list = remember(data.tracks, p) { p.fill(data.tracks, model.app.listening.value, System.currentTimeMillis()) }
                        ListRow(p.name, "${songs(list.size)}  ·  fills itself", list.firstOrNull(), Pin(PinKind.SMART, p.id)) { model.open(Detail.OfRules(p.id)) }
                    }
                    items(data.playlists.filter { fold(query) in fold(it.name) }, key = { it.id }) { p ->
                        ListRow(p.name, songs(p.trackIds.size), p.trackIds.firstNotNullOfOrNull(model.library::find), Pin(PinKind.PLAYLIST, p.id)) { model.open(Detail.OfPlaylist(p.id)) }
                    }
                }
                else -> {
                    item { Spacer(Modifier.height(10.dp)) }
                    if (groups.isEmpty()) item { Label("Nothing matches.", Type.body, Ink.soft, Modifier.padding(20.dp)) }
                    items(groups, key = { it.key }) { g ->
                        ListRow(g.name, if (view == View.FOLDERS && '/' in g.key) "${songs(g.tracks.size)}  ·  ${g.key.substringBeforeLast('/')}" else songs(g.tracks.size), g.tracks[0], if (view == View.ARTISTS) Pin(PinKind.ARTIST, g.key) else null) {
                            model.open(when (view) { View.ARTISTS -> Detail.OfArtist(g.key); View.GENRES -> Detail.OfGenre(g.key); else -> Detail.OfFolder(g.key) })
                        }
                    }
                }
            }
        }
        // Below the title row, so the bar never covers its button.
        if (letters) LetterBar(songs, list, Modifier.align(Alignment.TopEnd).padding(top = padding.calculateTopPadding() + 64.dp, bottom = padding.calculateBottomPadding()))
    }
}

@Composable
fun NewPlaylist(modifier: Modifier = Modifier, tracks: List<Track> = emptyList(), done: () -> Unit = {}) {
    val model = LocalModel.current
    var name by remember { mutableStateOf("") }
    fun create() {
        if (name.isBlank()) return
        val p = model.library.createPlaylist(name)
        if (tracks.isNotEmpty()) model.library.addTo(p.id, tracks)
        name = ""
        done()
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Field(name, "New playlist name", Modifier.weight(1f), action = androidx.compose.ui.text.input.ImeAction.Done, onSubmit = ::create) { name = it }
        IconAction(R.drawable.ic_plus, "Create playlist", if (name.isBlank()) Ink.faint else accent, enabled = name.isNotBlank(), onClick = ::create)
    }
}

/** A playlist, artist, genre or folder in a list. */
@Composable
private fun ListRow(name: String, note: String, cover: Track?, pin: Pin?, onClick: () -> Unit) {
    val data by LocalModel.current.library.store.state.collectAsState()
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Cover(cover, Modifier.size(52.dp), 7.dp)
        Column(Modifier.weight(1f).padding(start = 14.dp)) { Label(name, Type.row); Label(note, Type.small, Ink.soft) }
        if (pin != null && pin in data.pins) Glyph(R.drawable.ic_pin, accent, 16.dp)
    }
}

/** Keeps this page at the top of Home. */
@Composable
private fun PinAction(pin: Pin) {
    val model = LocalModel.current
    val data by model.library.store.state.collectAsState()
    val on = pin in data.pins
    IconAction(R.drawable.ic_pin, if (on) "Unpin from Home" else "Pin to Home", if (on) accent else Ink.soft, 19.dp) { model.library.togglePin(pin); model.app.message(if (on) "Unpinned" else "Pinned to the top of Home") }
}

@Composable
private fun ListActions(tracks: List<Track>, modifier: Modifier = Modifier) {
    val model = LocalModel.current
    Row(modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MainButton("Play", R.drawable.ic_play, enabled = tracks.isNotEmpty()) { model.play(tracks[0], tracks) }
        QuietButton("Shuffle", R.drawable.ic_shuffle) { model.shufflePlay(tracks) }
        IconAction(R.drawable.ic_square_check_big, "Select songs", if (model.picked != null) accent else Ink.soft, 19.dp, enabled = tracks.isNotEmpty()) { model.pickAll(tracks) }
        Spacer(Modifier.weight(1f))
        Column(horizontalAlignment = Alignment.End) { Label("${tracks.size}", Type.mono, Ink.soft); Label((tracks.sumOf { it.duration } / 60).roundToInt().let { if (it < 60) "${it}m" else "${it / 60}h" }, Type.mono, Ink.faint) }
    }
}

@Composable
private fun DetailTop(title: String, sub: String, cover: Track?, actions: @Composable () -> Unit = {}) {
    val model = LocalModel.current
    Row(Modifier.padding(horizontal = 6.dp, vertical = 4.dp)) {
        IconAction(R.drawable.ic_chevron_left, "Back") { model.back() }
        Spacer(Modifier.weight(1f))
        actions()
    }
    Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.Bottom) {
        Cover(cover, Modifier.size(124.dp), 10.dp)
        Column(Modifier.padding(start = 16.dp)) {
            Label(title, Type.hero.copy(fontSize = Type.title.fontSize * 1.15f, lineHeight = Type.hero.lineHeight * 0.85f), lines = 3)
            Label(sub, Type.body, Ink.soft, Modifier.padding(top = 4.dp), lines = 2)
        }
    }
}

@Composable
private fun AlbumDetail(key: String, padding: PaddingValues) {
    val model = LocalModel.current
    val data by model.library.store.state.collectAsState()
    val now by model.now.collectAsState()
    val album = remember(data.tracks, key) { groupAlbums(data.tracks).firstOrNull { it.key == key } }
    if (album == null) { LaunchedEffect(Unit) { model.back() }; return }
    LazyColumn(contentPadding = padding, modifier = Modifier.fillMaxSize()) {
        item { DetailTop(album.title, listOfNotNull(album.artist, album.year?.toString()).joinToString("  ·  "), album.tracks[0]) { PinAction(Pin(PinKind.ALBUM, key)); IconAction(R.drawable.ic_list_music, "Add album to a playlist", Ink.soft) { model.sheet = Sheet.AddTo(album.tracks) } } }
        item { ListActions(album.tracks) }
        itemsIndexed(album.tracks, key = { _, t -> t.id }) { i, t -> TrackRow(t, now.track?.id == t.id, number = t.trackNo ?: (i + 1)) { model.play(t, album.tracks) } }
    }
}

@Composable
private fun SmartDetail(kind: LibraryFilter, padding: PaddingValues) {
    val model = LocalModel.current
    val data by model.library.store.state.collectAsState()
    val now by model.now.collectAsState()
    val list = remember(data, kind) { filterTracks(data.tracks + if (kind == LibraryFilter.LIKED) model.library.demoTracks(data) else emptyList(), kind, "") }
    val name = when (kind) { LibraryFilter.LOSSLESS -> "FLAC & lossless"; LibraryFilter.HIRES -> "24-bit hi-res"; else -> "Favorites" }
    LazyColumn(contentPadding = padding, modifier = Modifier.fillMaxSize()) {
        item { DetailTop(name, "Updates by itself", list.firstOrNull()) }
        item { ListActions(list) }
        items(list, key = { it.id }) { t -> TrackRow(t, now.track?.id == t.id) { model.play(t, list) } }
    }
}

@Composable
private fun PlaylistDetail(id: String, padding: PaddingValues) {
    val model = LocalModel.current
    val context = LocalContext.current
    val data by model.library.store.state.collectAsState()
    val now by model.now.collectAsState()
    val p = data.playlists.firstOrNull { it.id == id }
    if (p == null) { LaunchedEffect(Unit) { model.back() }; return }
    val list = remember(data, id) { p.trackIds.mapNotNull(model.library::find) }
    var renaming by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    if (asking) Ask("Delete ${p.name}?", "The songs stay in your library.", "Delete", { asking = false }) { model.library.deletePlaylist(id) }
    var name by remember(p.name) { mutableStateOf(p.name) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/x-mpegurl")) { uri: Uri? ->
        if (uri != null) runCatching { context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(toM3u8(p, model.library::find).toByteArray()) } }
            .onSuccess { model.app.message("Playlist exported") }.onFailure { model.app.message("Couldn't write that file") }
    }
    val state = rememberLazyListState()
    val drag = rememberReorder(state, first = 2) { from, to -> model.library.reorder(id, p.trackIds.indexOf(list[from].id), p.trackIds.indexOf(list[to].id)) }
    LazyColumn(state = state, contentPadding = padding, modifier = Modifier.fillMaxSize()) {
        item {
            DetailTop(p.name, "Playlist", list.firstOrNull()) {
                PinAction(Pin(PinKind.PLAYLIST, id))
                IconAction(R.drawable.ic_pencil, "Rename", Ink.soft, 19.dp) { renaming = !renaming }
                IconAction(R.drawable.ic_share, "Export as M3U8", Ink.soft, 19.dp) { export.ask(model, "${p.name}.m3u8") }
                IconAction(R.drawable.ic_trash_2, "Delete playlist", Ink.soft, 19.dp) { asking = true }
            }
            if (renaming) Field(name, "Playlist name", Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp), action = androidx.compose.ui.text.input.ImeAction.Done, onSubmit = { model.library.rename(id, name); renaming = false }) { name = it }
        }
        item { if (list.isEmpty()) Label("Add songs from their menu.", Type.body, Ink.soft, Modifier.padding(20.dp)) else ListActions(list) }
        items(list, key = { it.id }) { t ->
            TrackRow(t, now.track?.id == t.id, Modifier.then(drag.item(t.id)), playlistId = id, extra = {
                Box(Modifier.then(drag.handle(t.id)).size(width = 40.dp, height = 48.dp), contentAlignment = Alignment.Center) { Glyph(R.drawable.ic_grip_vertical, Ink.faint, 19.dp) }
            }) { model.play(t, list) }
        }
    }
}

@Composable
private fun MixDetail(id: String, padding: PaddingValues) {
    val model = LocalModel.current
    val data by model.library.store.state.collectAsState()
    val mixes by model.app.mixes.store.state.collectAsState()
    val now by model.now.collectAsState()
    val mix = mixes.mixes.firstOrNull { it.id == id }
    if (mix == null) { LaunchedEffect(Unit) { model.back() }; return }
    val list = remember(data, mix) { mix.trackIds.mapNotNull(model.library::find).filter { it.isFull }.distinctBy { it.id } }
    LazyColumn(contentPadding = padding, modifier = Modifier.fillMaxSize()) {
        item { DetailTop(mix.name, mix.note, list.firstOrNull()) { IconAction(R.drawable.ic_folder_plus, "Keep as a playlist", Ink.soft, 19.dp) { model.sheet = Sheet.AddTo(list) } } }
        item { ListActions(list) }
        items(list, key = { it.id }) { t -> TrackRow(t, now.track?.id == t.id) { model.play(t, list) } }
        item { Label("New every day. To keep this one, save it as a playlist.", Type.small, Ink.faint, Modifier.padding(20.dp), lines = 2) }
    }
}

@Composable
private fun MoodDetail(mood: app.lucy.core.Mood, padding: PaddingValues) {
    val model = LocalModel.current
    val now by model.now.collectAsState()
    val albums by model.app.listener.albums.collectAsState()
    // Songs that are found while the page is open come in at the end, so nothing jumps under a finger.
    val album = albums.firstOrNull { it.mood == mood }
    if (album == null) { LaunchedEffect(Unit) { model.back() }; return }
    val order = remember { HashMap<String, Int>() }
    val list = remember(album) { album.tracks.onEach { order.getOrPut(it.id) { order.size } }.sortedBy { order[it.id] } }
    LazyColumn(contentPadding = padding, modifier = Modifier.fillMaxSize()) {
        item { DetailTop(mood.title, "${mood.note} from your own music", album.cover) { IconAction(R.drawable.ic_folder_plus, "Keep as a playlist", Ink.soft, 19.dp) { model.sheet = Sheet.AddTo(list) } } }
        item { ListActions(list) }
        items(list, key = { it.id }) { t -> TrackRow(t, now.track?.id == t.id) { model.play(t, list) } }
        item { Label("Lucy chose these from the genre, the words and the sound. New songs join by themselves.", Type.small, Ink.faint, Modifier.padding(20.dp), lines = 2) }
    }
}

@Composable
private fun RulesDetail(id: String, padding: PaddingValues) {
    val model = LocalModel.current
    val data by model.library.store.state.collectAsState()
    val now by model.now.collectAsState()
    val p = data.smart.firstOrNull { it.id == id }
    if (p == null) { LaunchedEffect(Unit) { model.back() }; return }
    // Counts change while a song plays. The list only follows when the page is opened again, so it never jumps under a finger.
    val list = remember(data.tracks, p) { p.fill(data.tracks, model.app.listening.value, System.currentTimeMillis()) }
    var asking by remember { mutableStateOf(false) }
    if (asking) Ask("Delete ${p.name}?", "The songs stay in your library.", "Delete", { asking = false }) { model.library.deleteSmart(id) }
    LazyColumn(contentPadding = padding, modifier = Modifier.fillMaxSize()) {
        item {
            DetailTop(p.name, p.describe(), list.firstOrNull()) {
                PinAction(Pin(PinKind.SMART, id))
                IconAction(R.drawable.ic_pencil, "Change the rules", Ink.soft, 19.dp) { model.sheet = Sheet.Rules(p) }
                IconAction(R.drawable.ic_trash_2, "Delete smart playlist", Ink.soft, 19.dp) { asking = true }
            }
        }
        item { if (list.isEmpty()) Label("No song fits these rules yet.", Type.body, Ink.soft, Modifier.padding(20.dp)) else ListActions(list) }
        items(list, key = { it.id }) { t -> TrackRow(t, now.track?.id == t.id) { model.play(t, list) } }
    }
}

@Composable
private fun ArtistDetail(key: String, padding: PaddingValues) {
    val model = LocalModel.current
    val data by model.library.store.state.collectAsState()
    val now by model.now.collectAsState()
    val g = remember(data.tracks, key) { groupArtists(data.tracks).firstOrNull { it.key == key } }
    if (g == null) { LaunchedEffect(Unit) { model.back() }; return }
    val albums = remember(g) { groupAlbums(g.tracks).filter { it.tracks.size > 1 }.sortedByDescending { it.year ?: 0 } }
    val list = remember(g) { byLetter(g.tracks).tracks }
    LazyColumn(contentPadding = padding, modifier = Modifier.fillMaxSize()) {
        item { DetailTop(g.name, if (albums.isEmpty()) "Artist" else "Artist  ·  ${albums.size} ${if (albums.size == 1) "album" else "albums"}", list[0]) { PinAction(Pin(PinKind.ARTIST, key)) } }
        item { ListActions(list) }
        if (albums.isNotEmpty()) item { AlbumShelf(albums); Spacer(Modifier.height(14.dp)) }
        items(list, key = { it.id }) { t -> TrackRow(t, now.track?.id == t.id) { model.play(t, list) } }
    }
}

@Composable
private fun GroupDetail(key: String, note: String, group: (List<Track>) -> List<Group>, padding: PaddingValues) {
    val model = LocalModel.current
    val data by model.library.store.state.collectAsState()
    val now by model.now.collectAsState()
    val g = remember(data.tracks, key) { group(data.tracks).firstOrNull { it.key == key } }
    if (g == null) { LaunchedEffect(Unit) { model.back() }; return }
    LazyColumn(contentPadding = padding, modifier = Modifier.fillMaxSize()) {
        item { DetailTop(g.name, note, g.tracks[0]) }
        item { ListActions(g.tracks) }
        items(g.tracks, key = { it.id }) { t -> TrackRow(t, now.track?.id == t.id) { model.play(t, g.tracks) } }
    }
}
