package app.lucy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lucy.R
import app.lucy.core.cleanTitle
import androidx.compose.ui.text.input.ImeAction
import app.lucy.data.lacksCover
import app.lucy.core.SongName
import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.core.coverName
import app.lucy.core.isFull
import app.lucy.core.net.Archive
import app.lucy.data.CoverFinder
import app.lucy.data.withCover
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheets() {
    val model = LocalModel.current
    val sheet = model.sheet ?: return
    if (sheet == Sheet.LockScreen) return LockScreenPreview()
    ModalBottomSheet(onDismissRequest = { model.sheet = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Ink.surface, contentColor = Ink.text, scrimColor = Ink.base.copy(alpha = 0.7f)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp)) {
            when (sheet) {
                is Sheet.TrackMenu -> TrackMenu(sheet)
                is Sheet.AddTo -> AddTo(sheet.tracks)
                is Sheet.Covers -> Covers(sheet.track)
                is Sheet.Names -> Names(sheet.track)
                Sheet.Devices -> Devices()
                Sheet.Sleep -> Sleep()
                Sheet.AddMusic -> Column(Modifier.padding(horizontal = 20.dp)) { Label("Add music", Type.title, modifier = Modifier.padding(bottom = 14.dp)); AddMusicButtons() }
                Sheet.Removed -> RemovedSongs()
                Sheet.LockScreen -> {}
            }
        }
    }
}

@Composable
private fun Action(icon: Int, text: String, note: String? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, Ink.soft, 20.dp)
        Column(Modifier.padding(start = 16.dp)) { Label(text, Type.row); if (note != null) Label(note, Type.small, Ink.faint, lines = 2) }
    }
}

/** A fact, not a button. */
@Composable
private fun CantSave(why: String) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(R.drawable.ic_wifi_off, Ink.faint, 20.dp)
        Column(Modifier.padding(start = 16.dp)) { Label("Can't be saved offline", Type.row, Ink.soft); Label(why, Type.small, Ink.faint, lines = 2) }
    }
}

@Composable
private fun TrackMenu(sheet: Sheet.TrackMenu) {
    val model = LocalModel.current
    val data by model.library.store.state.collectAsState()
    val t = remember(data, sheet) { model.library.find(sheet.track.id) ?: sheet.track }
    val saved = data.tracks.any { it.id == t.id }
    fun close(next: Sheet? = null) { model.sheet = next }
    Row(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Cover(t, Modifier.size(54.dp))
        Column(Modifier.padding(start = 14.dp)) { Label(t.title, Type.title); Label(listOf(t.artist, t.album).filter { it.isNotEmpty() }.joinToString("  ·  "), Type.small, Ink.soft) }
    }
    if (t.isFull) {
        Action(R.drawable.ic_list_music, "Play next") { close(); model.enqueue(listOf(t), true) }
        Action(R.drawable.ic_plus, "Add to queue") { close(); model.enqueue(listOf(t), false) }
    }
    if (t.kind == TrackKind.REMOTE && !saved) Action(R.drawable.ic_library, "Save to library") { model.library.save(t); close(); model.app.message("Saved") }
    Action(if (t.liked) R.drawable.ic_heart_filled else R.drawable.ic_heart, if (t.liked) "Unlike" else "Like") { model.library.toggleLike(t); close() }
    // Saving comes before playlists: a playlist only remembers a song, it does not make it play offline.
    if (t.streamUrl != null) {
        if (t.uri != null) Action(R.drawable.ic_trash_2, "Remove download") { model.app.downloads.removeCopy(t); close() }
        else if (t.downloadable) Action(R.drawable.ic_download, "Download to library", "Plays offline, with cover and lyrics. The artist allows it.") { model.app.downloads.start(t); close() }
        else CantSave("The artist only allows streaming, so it needs internet, also in a playlist.")
    } else if (t.kind == TrackKind.REMOTE) CantSave("The full song is only on YouTube, so it needs internet, also in a playlist.")
    if (t.kind != TrackKind.DEMO) Action(R.drawable.ic_folder_plus, "Add to playlist") { close(Sheet.AddTo(listOf(t))) }
    if (sheet.playlistId != null) Action(R.drawable.ic_x, "Remove from this playlist") { model.library.removeFrom(sheet.playlistId, t.id); close() }
    if (t.streamUrl != null) t.pageUrl?.let { url -> Action(R.drawable.ic_external_link, if (url.startsWith(Archive.BASE)) "Open on Internet Archive" else "Open on Audius") { close(); model.view(url) } }
    if (t.previewUrl != null) Action(R.drawable.ic_sliders_vertical, "EQ 30s", "A clip through your EQ, works in the background") { close(); model.playClip(t) }
    if (t.kind != TrackKind.DEMO) {
        Action(R.drawable.ic_monitor_play, "Full song on YouTube", "In Lucy, with synced lyrics. Pauses when the screen is off.") { close(); model.playVideo(t) }
        Action(R.drawable.ic_external_link, "Open in YouTube Music") { close(); model.openInYouTubeMusic(t) }
        if (saved && t.kind == TrackKind.LOCAL) Action(R.drawable.ic_pencil, "Edit song and artist") { close(Sheet.Names(t)) }
        if (saved) Action(R.drawable.ic_image, "Change cover") { close(Sheet.Covers(t)) }
        if (saved) Action(R.drawable.ic_trash_2, "Remove from library", if (t.kind == TrackKind.LOCAL) "The file stays on your phone" else null) { model.library.remove(t); close() }
    }
}

@Composable
private fun AddTo(tracks: List<Track>) {
    val model = LocalModel.current
    val data by model.library.store.state.collectAsState()
    Label("Add to playlist", Type.title, modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 12.dp))
    NewPlaylist(Modifier.padding(horizontal = 20.dp), tracks) { model.sheet = null }
    for (p in data.playlists) Action(R.drawable.ic_list_music, p.name, "${p.trackIds.size} songs") { model.library.addTo(p.id, tracks); model.sheet = null; model.app.message("Added to ${p.name}") }
}

private enum class CoverSource(val label: String) { YOUTUBE("YouTube"), OFFICIAL("Album art") }

/** For the songs Lucy cannot be sure of. The file itself is not changed. */
@Composable
private fun Names(track: Track) {
    val model = LocalModel.current
    var title by remember { mutableStateOf(track.title) }
    var artist by remember { mutableStateOf(if (track.artist == "Unknown artist") "" else track.artist) }
    Column(Modifier.padding(horizontal = 20.dp)) {
        Label("Edit song and artist", Type.title, modifier = Modifier.padding(bottom = 12.dp))
        Label("Song", Type.small, Ink.faint, Modifier.padding(bottom = 6.dp))
        Field(title, "Song name", action = ImeAction.Next) { title = it }
        Label("Artist", Type.small, Ink.faint, Modifier.padding(top = 12.dp, bottom = 6.dp))
        Field(artist, "Artist name", action = ImeAction.Done) { artist = it }
        if (artist.isNotBlank()) QuietButton("Swap them", R.drawable.ic_arrow_up_down, Modifier.padding(top = 12.dp)) { val song = artist; artist = cleanTitle(title); title = song }
        MainButton("Save", modifier = Modifier.padding(vertical = 16.dp), enabled = title.isNotBlank()) {
            model.library.change(track.id) {
                // The new names are also a new chance to find a cover and lyrics.
                it.copy(title = title.trim(), artist = artist.trim().ifEmpty { "Unknown artist" }, namesByHand = true, coverSearch = if (it.lacksCover) 0 else it.coverSearch, lyricSearch = if (it.hasLyrics) it.lyricSearch else 0)
            }
            model.sheet = null
        }
    }
}

@Composable
private fun Covers(track: Track) {
    val model = LocalModel.current
    var source by remember { mutableStateOf(if (track.kind == TrackKind.LOCAL) CoverSource.YOUTUBE else CoverSource.OFFICIAL) }
    val name = remember { coverName(track) ?: SongName(track.artist, track.title) }
    var query by remember(source) { mutableStateOf(if (source == CoverSource.YOUTUBE) "${name.artist} ${name.title}".trim() else "${track.artist} ${track.album.ifEmpty { track.title }}") }
    var term by remember(source) { mutableStateOf(query) }
    // Each result is a stand-in track, so the grid and its loading states are the same for both sources.
    val found by produceState<List<Track>?>(null, source, term) {
        value = null
        value = try {
            if (source == CoverSource.OFFICIAL) model.app.catalog.search(term, 25).distinctBy { it.coverUrl }
            else {
                val want = SongName("", term)
                val songs = try { model.app.catalog.songs(want, track.duration).distinctBy { it.art }.take(12) } catch (_: java.io.IOException) { emptyList() }
                val videos = try { model.app.catalog.videos(want, track.duration, 12) } catch (e: java.io.IOException) { if (songs.isEmpty()) throw e else emptyList() }
                // previewUrl carries the full-size art to the tap below.
                (songs + videos).map { Track(it.videoId, TrackKind.REMOTE, it.title, it.channel, coverUrl = CoverFinder.preview(it), previewUrl = it.art) }
            }
        } catch (_: java.io.IOException) { emptyList() }
    }
    Column(Modifier.padding(horizontal = 20.dp)) {
        Label("Choose a cover", Type.title, modifier = Modifier.padding(bottom = 12.dp))
        Row(Modifier.padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (s in CoverSource.entries) Choice(s.label, s == source) { source = s } }
        val own = track.ownCover
        if (own != null && own != track.coverFile) QuietButton("Put back the file's own cover", R.drawable.ic_file_music, Modifier.padding(bottom = 12.dp)) {
            model.library.change(track.id) { it.withCover(own) }
            model.sheet = null
        }
        Field(query, "Album or song", icon = R.drawable.ic_search, onSubmit = { term = query }) { query = it }
        Spacer(Modifier.height(14.dp))
        when {
            found == null -> Label("Looking for covers", Type.body, Ink.faint)
            found!!.isEmpty() -> Label("No covers found. Check the connection or change the words.", Type.body, Ink.soft, lines = 3)
            else -> LazyVerticalGrid(GridCells.Fixed(3), Modifier.heightIn(max = 420.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(found!!) { c ->
                    val video = source == CoverSource.YOUTUBE
                    Column(Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClickLabel = "Use the cover of ${if (video) c.title else c.album}") {
                        if (video) model.app.covers.use(track, c.id, c.previewUrl) { model.app.message("Couldn't load that cover. Check the connection.") }
                        else {
                            // The whole album gets it, because that is what a cover belongs to.
                            val ids = model.library.store.value.tracks.filter { it.id == track.id || app.lucy.core.sameAlbum(it, track) }.map { it.id }
                            ids.forEach { id -> model.library.change(id) { it.withCover(null, c.coverUrl) } }
                        }
                        model.sheet = null
                    }) {
                        Cover(c)
                        if (video) Label(c.title, Type.small, Ink.soft, Modifier.padding(top = 4.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun Devices() {
    val model = LocalModel.current
    val s by model.settings.collectAsState()
    Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp)) {
        Label("Output profile", Type.title)
        Label("Each one keeps its own EQ and lyric delay. Connected now: ${model.app.output.current.name}.", Type.small, Ink.faint, Modifier.padding(top = 3.dp), lines = 3)
    }
    for (p in s.profiles) {
        val on = p.id == s.activeProfile
        Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).background(if (on) Ink.raised else Ink.surface).clickable(role = Role.RadioButton) { model.app.useProfile(p.id) }.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(profileIcon(p.id), if (on) accent else Ink.soft, 20.dp)
            Column(Modifier.weight(1f).padding(start = 16.dp)) {
                Label(p.name, Type.row, if (on) accent else Ink.text)
                Label("${s.preset(p.presetId).name}${if (p.eq != null) ", edited" else ""}  ·  ${p.hint}", Type.small, Ink.faint)
            }
            Label("${p.latencyMs} ms", Type.mono, Ink.soft)
        }
    }
    LineSlider("Lyric delay", "Matches Bluetooth lag", s.profile.latencyMs.toFloat(), range = 0f..500f, text = { "${it.toInt()} ms" }, step = 10f) { v -> model.app.settings.update { it.withProfile { p -> p.copy(latencyMs = v.toInt()) } } }
    SwitchRow("Switch by itself", "Follow the headphones you connect.", s.followOutput) { on -> model.app.settings.update { it.copy(followOutput = on) }; if (on) model.app.useProfile(model.app.output.current.profileId) }
}

@Composable
private fun Sleep() {
    val model = LocalModel.current
    val timer by model.app.bus.sleep.collectAsState()
    val left by produceState(0L, timer) { while (true) { value = (timer?.endsAt ?: 0) - android.os.SystemClock.elapsedRealtime(); delay(500) } }
    Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp)) {
        Label("Sleep timer", Type.title)
        Label(
            when { timer == null -> "Fades out, then pauses."; timer!!.endOfTrack -> "Pauses after this song."; else -> "Pauses in ${app.lucy.core.formatTime(left / 1000.0)}." },
            Type.body, Ink.soft, Modifier.padding(top = 4.dp),
        )
    }
    for (m in listOf(15, 30, 45, 60, 90)) Action(R.drawable.ic_timer, "$m minutes") { model.sleepIn(m); model.sheet = null }
    Action(R.drawable.ic_music, "End of this song") { model.sleepAtEnd(); model.sheet = null }
    if (timer != null) Action(R.drawable.ic_x, "Turn off") { model.sleepIn(null); model.sheet = null }
}

/** What the lock screen shows, with three live lines. Works for files, demos, clips and YouTube. */
@Composable
private fun LockScreenPreview() {
    val model = LocalModel.current
    val now by model.now.collectAsState()
    val settings by model.settings.collectAsState()
    val clock by produceState(LocalDateTime.now()) { while (true) { value = LocalDateTime.now(); delay(1000) } }
    val track = now.track
    androidx.activity.compose.BackHandler { model.sheet = null }
    Box(Modifier.fillMaxSize().background(Ink.base).quietClick("Lock screen preview") {}) {
        Backdrop(track, Modifier.fillMaxSize(), 0.75f)
        Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { IconAction(R.drawable.ic_x, "Close preview", Ink.soft) { model.sheet = null } }
            Label(clock.format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.getDefault())), Type.row, Ink.soft)
            Label(clock.format(DateTimeFormatter.ofPattern("H:mm")), Type.hero.copy(fontSize = 82.sp, lineHeight = 90.sp, fontWeight = FontWeight.SemiBold))
            Spacer(Modifier.weight(1f))
            for (o in -1..1) {
                val line = currentLine(o)
                androidx.compose.material3.Text(line, style = if (o == 0) Type.lyric else Type.row, color = if (o == 0) accent else Ink.soft, textAlign = TextAlign.Center, minLines = if (o == 0) 2 else 1, maxLines = 3, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp).quietClick("Line") {})
            }
            Spacer(Modifier.weight(1f))
            if (track == null) Label("Play a song to see it here.", Type.body, Ink.soft, Modifier.padding(bottom = 60.dp))
            else Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Ink.raised.copy(alpha = 0.86f)).padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Cover(track, Modifier.size(58.dp))
                    Column(Modifier.weight(1f).padding(start = 14.dp)) { Label(track.title, Type.row); Label(track.artist, Type.small, Ink.soft) }
                }
                Scrubber(track, Modifier.padding(top = 8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    IconAction(R.drawable.ic_skip_back, "Previous", size = 25.dp) { model.previous() }
                    IconAction(if (now.playing) R.drawable.ic_pause else R.drawable.ic_play, if (now.playing) "Pause" else "Play", accent, 29.dp) { model.toggle() }
                    IconAction(R.drawable.ic_skip_forward, "Next", size = 25.dp) { model.next() }
                }
            }
            Label(
                if (now.video) "Preview. YouTube itself pauses when the phone locks." else if (settings.lockScreenLyrics) "Preview. The real lock screen shows the current line as the title." else "Preview. Turn on lock screen lyrics in the EQ tab.",
                Type.small, Ink.faint, Modifier.padding(vertical = 14.dp), lines = 2,
            )
        }
    }
}
