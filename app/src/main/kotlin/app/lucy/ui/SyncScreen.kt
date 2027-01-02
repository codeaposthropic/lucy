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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.lucy.R
import app.lucy.core.JobStage
import app.lucy.core.Lookup
import app.lucy.core.SongName
import app.lucy.core.SyncJob
import app.lucy.core.SyncLink
import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.core.applying
import app.lucy.core.matchTrack
import app.lucy.core.parseVideoId
import app.lucy.core.splitArtistTitle
import app.lucy.data.CoverPhase
import app.lucy.data.LyricsPhase
import app.lucy.data.coverSearched
import app.lucy.data.lacksCover
import app.lucy.data.lacksLyrics
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun SyncScreen(padding: PaddingValues) {
    val model = LocalModel.current
    val scope = rememberCoroutineScope()
    val data by model.library.store.state.collectAsState()
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }

    fun add(text: String) {
        val ids = text.split(Regex("\\s+")).mapNotNull(::parseVideoId).distinct()
        if (ids.isEmpty()) { note = "That isn't a YouTube video link."; return }
        busy = true
        note = null
        scope.launch {
            var failed = 0
            for (id in ids) {
                if (model.library.store.value.links.any { it.videoId == id }) { note = "Already on the list."; continue }
                when (val r = model.app.catalog.lookup(id)) {
                    is Lookup.Failed -> { failed++; note = r.reason }
                    is Lookup.Found -> {
                        val name = splitArtistTitle(r.title, r.channel)
                        val match = matchTrack(name, model.library.store.value.tracks)
                        val cover = runCatching { model.app.catalog.search("${name.artist} ${name.title}", 5).firstOrNull()?.coverUrl }.getOrNull()
                        val t = System.currentTimeMillis()
                        model.library.store.update { d -> d.copy(links = listOf(SyncLink(id, r.title, r.channel, name.title, name.artist, match?.id, cover, t, t)) + d.links) }
                    }
                }
            }
            if (failed < ids.size) input = ""
            busy = false
        }
    }

    fun recheck() {
        busy = true
        scope.launch {
            for (l in model.library.store.value.links) {
                val r = model.app.catalog.lookup(l.videoId)
                val name = SongName(l.artist, l.title)
                model.library.store.update { d ->
                    d.copy(links = d.links.map { if (it.videoId == l.videoId) it.applying(r, System.currentTimeMillis()).copy(matchedTrackId = it.matchedTrackId?.takeIf { id -> d.tracks.any { t -> t.id == id } } ?: matchTrack(name, d.tracks)?.id) else it })
                }
            }
            busy = false
        }
    }

    LaunchedEffect(model.sharedLink) { model.sharedLink?.let { input = it; add(it); model.sharedLink = null } }

    LazyColumn(contentPadding = padding, modifier = Modifier.fillMaxSize()) {
        item {
            Label("Sync", Type.hero, modifier = Modifier.padding(start = 20.dp, top = 14.dp))
            Connections()
            SectionTitle("YouTube links")
            Label("Paste YouTube links, or share one to Lucy. She cleans the title, finds the song in your library and remembers it even if the video disappears.", Type.body, Ink.soft, Modifier.padding(horizontal = 20.dp).padding(bottom = 14.dp), lines = 5)
            Field(input, "Paste one or more links", Modifier.padding(horizontal = 20.dp), R.drawable.ic_link, lines = 4) { input = it }
            Row(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MainButton(if (busy) "Working…" else "Add links", R.drawable.ic_plus, enabled = !busy && input.isNotBlank()) { add(input) }
                if (data.links.isNotEmpty()) QuietButton("Check all", R.drawable.ic_refresh_cw) { if (!busy) recheck() }
            }
            note?.let { Label(it, Type.small, accent, Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp), lines = 3) }
        }
        if (data.links.isNotEmpty()) item { SectionTitle("Linked songs") }
        items(data.links, key = { it.videoId }) { LinkRow(it, data.tracks) }
        item { LookSettings() }
        item { BackupSettings() }
        item { NewSongsSettings() }
        item { CoverSettings() }
        item { LyricSettings() }
        item { DuplicateSettings() }
        item { TransferDemo(data.links) }
        item { KeyField() }
        item { Version() }
    }
}

@Composable
private fun LinkRow(link: SyncLink, tracks: List<Track>) {
    val model = LocalModel.current
    val match = tracks.firstOrNull { it.id == link.matchedTrackId }
    val shown = match ?: Track("yt${link.videoId}", TrackKind.REMOTE, link.title, link.artist, coverUrl = link.coverUrl)
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Play") { if (match != null) model.play(match) else if (link.tombstone == null) model.playVideo(shown) else model.app.message("The video is gone and no file matches yet.") }.padding(start = 20.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(shown, Modifier.size(50.dp), 7.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Label(link.title, Type.row)
            Label(link.artist, Type.small, Ink.soft)
            Label(
                (if (match != null) "Matches ${match.fileName ?: match.title}" else "No file yet, plays on YouTube") + (link.tombstone?.let { ". ${it.reason}, entry kept" } ?: ""),
                Type.small, if (link.tombstone != null) accent else Ink.faint, lines = 2,
            )
        }
        if (match != null && link.coverUrl != null && match.coverUrl != link.coverUrl && match.coverFile == null)
            IconAction(R.drawable.ic_image, "Use the official cover for ${match.title}", Ink.soft, 19.dp) { model.library.change(match.id) { it.copy(coverUrl = link.coverUrl) } }
        IconAction(R.drawable.ic_trash_2, "Remove link", Ink.faint, 18.dp) { model.library.store.update { d -> d.copy(links = d.links.filter { it.videoId != link.videoId }) } }
    }
}

/** So that a question about a problem can be answered with a number. */
@Composable
private fun Version() {
    val context = LocalContext.current
    val name = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
    Label("Lucy $name", Type.small, Ink.faint, Modifier.padding(horizontal = 20.dp, vertical = 18.dp))
}

@Composable
private fun CoverSettings() {
    val model = LocalModel.current
    val s by model.settings.collectAsState()
    val c by model.app.covers.status.collectAsState()
    val data by model.library.store.state.collectAsState()
    val unmatched = data.tracks.count { it.lacksCover && it.coverSearched }
    SectionTitle("Covers and names for your songs", note = when (c.phase) {
        CoverPhase.LOOKING -> "Working on it, ${c.left} left."
        CoverPhase.NEEDS_WIFI -> "${songs(c.left)} waiting for Wi-Fi."
        CoverPhase.OFFLINE -> "${songs(c.left)} waiting for a connection."
        CoverPhase.TROUBLE -> "${songs(c.left)} waiting. ${again(c)}" + (c.refusal?.let { " (YouTube: ${it.status})" } ?: "")
        CoverPhase.PAUSED -> "Stopped with ${songs(c.left)} to go."
        else -> if (unmatched > 0) "${songs(unmatched)} had no clear match on YouTube." else "Covers you pick yourself are never replaced."
    })
    SwitchRow("Find covers on YouTube", "Album art from YouTube Music for the songs on this phone. A clear match also corrects the song and artist names. Goes on with Lucy closed, whenever Android allows it. Lucy sends the song's name and artist, and keeps the picture for offline.", s.autoCovers) { on -> model.app.settings.update { it.copy(autoCovers = on) } }
    if (s.autoCovers) {
        SwitchRow("Also on mobile data", "For covers and lyrics. Otherwise Lucy waits for Wi-Fi.", s.coversOnMobile) { on -> model.app.settings.update { it.copy(coversOnMobile = on) } }
        if (c.phase == CoverPhase.PAUSED || c.phase == CoverPhase.TROUBLE) QuietButton("Continue", R.drawable.ic_image, Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) { model.app.covers.resume() }
        else if (c.phase == CoverPhase.IDLE && unmatched > 0) QuietButton("Look again", R.drawable.ic_refresh_cw, Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) { model.app.covers.lookAgain() }
    }
}

@Composable
private fun LyricSettings() {
    val model = LocalModel.current
    val s by model.settings.collectAsState()
    val l by model.app.lyricsFinder.status.collectAsState()
    val data by model.library.store.state.collectAsState()
    val listening by model.app.listener.left.collectAsState()
    val missing = data.tracks.count { it.lacksLyrics }
    SectionTitle("Lyrics for your songs", note = when (l.phase) {
        LyricsPhase.LOOKING -> "Working on it, ${l.left} left."
        LyricsPhase.AFTER_COVERS -> "${songs(l.left)} next, once their names are checked."
        LyricsPhase.NEEDS_WIFI -> "${songs(l.left)} waiting for Wi-Fi."
        LyricsPhase.OFFLINE -> "${songs(l.left)} waiting for a connection."
        LyricsPhase.TROUBLE -> "A lyrics service didn't answer. ${songs(l.left)} will be tried again."
        else -> if (missing > 0) "${songs(missing)} had no synced lyrics." else "Kept on this phone, so they follow along offline too."
    })
    SwitchRow("Get synced lyrics", "For all songs on this phone, without playing them. From YouTube Music, or else LRCLIB. Goes on with Lucy closed, whenever Android allows it. Lucy sends the song's name and artist.", s.autoLyrics) { on -> model.app.settings.update { it.copy(autoLyrics = on) } }
    SwitchRow("Listen to my songs", "Lines lyrics up with the voice in each song and fills the albums by mood. Happens on this phone, nothing is sent." + if (listening > 0) " ${if (listening == 1) "1 song" else "$listening songs"} to go." else "", s.listen) { on -> model.app.settings.update { it.copy(listen = on) } }
    if (l.phase == LyricsPhase.TROUBLE) QuietButton("Continue", R.drawable.ic_mic_vocal, Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) { model.app.lyricsFinder.resume() }
    else if (l.phase == LyricsPhase.IDLE && missing > 0) QuietButton("Look again", R.drawable.ic_refresh_cw, Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) { model.app.lyricsFinder.lookAgain() }
}

/** The .part safety steps, shown with made-up bytes. No YouTube audio is ever downloaded. */
@Composable
private fun TransferDemo(links: List<SyncLink>) {
    var jobs by remember { mutableStateOf<List<SyncJob>>(emptyList()) }
    val active = jobs.any { it.stage != JobStage.COMMITTED && it.stage != JobStage.FAILED }
    LaunchedEffect(active) {
        while (jobs.any { it.stage != JobStage.COMMITTED && it.stage != JobStage.FAILED }) {
            delay(130)
            // One file at a time, like a real queue. The last one is damaged on purpose.
            val i = jobs.indexOfFirst { it.stage != JobStage.COMMITTED && it.stage != JobStage.FAILED }
            jobs = jobs.mapIndexed { k, j -> if (k == i) j.step(700_000, corrupt = k == jobs.lastIndex && jobs.size > 1) else j }
        }
    }
    SectionTitle("Safe file queue", note = "A simulation of how files are written: a .part name first, the real name only after a size check. It moves no audio.")
    Column(Modifier.padding(horizontal = 20.dp)) {
        for (j in jobs) Column(Modifier.padding(vertical = 7.dp)) {
            Row { Label(j.path, Type.mono, if (j.stage == JobStage.FAILED) accent else Ink.text, Modifier.weight(1f)); Label(when (j.stage) { JobStage.QUEUED -> "Waiting"; JobStage.WRITING -> "Writing"; JobStage.VERIFYING -> "Checking"; JobStage.COMMITTED -> "Done"; JobStage.FAILED -> "Check failed, discarded" }, Type.small, Ink.faint) }
            Box(Modifier.padding(top = 5.dp).fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(Ink.line)) { Box(Modifier.fillMaxWidth(j.written.toFloat() / j.size).height(3.dp).background(accent)) }
        }
        QuietButton(if (jobs.isEmpty()) "Run the simulation" else "Run it again", R.drawable.ic_hard_drive_download, Modifier.padding(top = 6.dp)) {
            if (!active) jobs = links.filter { it.tombstone == null }.take(3).map { "${it.artist} - ${it.title}.flac" }.ifEmpty { listOf("Low Tide.flac", "Glass Relay.flac", "Night Bus Home.flac") }.mapIndexed { i, n -> SyncJob("$i", n, 9_000_000L + i * 2_400_000) }
        }
    }
}

@Composable
private fun KeyField() {
    val model = LocalModel.current
    val s by model.settings.collectAsState()
    SectionTitle("YouTube search", note = "Works without a key by reading YouTube's search page. Your own YouTube Data API key is more dependable. It stays on this phone.")
    Field(s.youtubeKey, "API key (optional)", Modifier.padding(horizontal = 20.dp), action = androidx.compose.ui.text.input.ImeAction.Done) { v -> model.app.settings.update { it.copy(youtubeKey = v.trim()) } }
}
