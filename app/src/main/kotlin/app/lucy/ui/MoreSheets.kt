package app.lucy.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.lucy.R
import app.lucy.core.Earphone
import app.lucy.core.EqSettings
import app.lucy.core.SmartPlaylist
import app.lucy.core.SortBy
import app.lucy.core.TUNE_STEPS
import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.core.cleanTitle
import app.lucy.core.fill
import app.lucy.core.isFull
import app.lucy.core.searchEarphones
import app.lucy.core.tuned
import app.lucy.data.Translator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.abs

@Composable
private fun Head(title: String, note: String? = null) = Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 10.dp)) {
    Label(title, Type.title, lines = 2)
    if (note != null) Label(note, Type.small, Ink.faint, Modifier.padding(top = 3.dp), lines = 5)
}

@Composable
private fun Pick(text: String, note: String?, on: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).background(if (on) Ink.raised else Ink.surface).clickable(role = Role.RadioButton, onClick = onClick).padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Label(text, Type.row, if (on) accent else Ink.text); if (!note.isNullOrEmpty()) Label(note, Type.small, Ink.faint, lines = 2) }
        if (on) Glyph(R.drawable.ic_check, accent, 18.dp)
    }
}

// ---- Selecting songs ----

/** What can be done with the ticked songs. */
@Composable
fun PickBar(modifier: Modifier = Modifier) {
    val model = LocalModel.current
    val ids = model.picked ?: return
    val list = remember(ids) { ids.mapNotNull(model.library::find) }
    var asking by remember { mutableStateOf(false) }
    if (asking) Ask("Remove ${songs(list.size)} from the library?", "Music files stay on your phone. Songs saved for offline are deleted.", "Remove", { asking = false }) { model.remove(list); model.stopPicking() }
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink.raised).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Label(if (list.isEmpty()) "Tap songs" else "${list.size}", Type.row, modifier = Modifier.weight(1f))
        val on = list.isNotEmpty()
        IconAction(R.drawable.ic_list_music, "Add to queue", enabled = on, size = 20.dp) { model.enqueue(list, false); model.stopPicking() }
        IconAction(R.drawable.ic_folder_plus, "Add to playlist", enabled = on, size = 20.dp) { model.sheet = Sheet.AddTo(list) }
        IconAction(R.drawable.ic_pencil, "Edit details", enabled = on, size = 20.dp) { model.sheet = Sheet.Edit(list) }
        IconAction(R.drawable.ic_trash_2, "Remove from library", enabled = on, size = 20.dp) { asking = true }
        IconAction(R.drawable.ic_x, "Stop selecting", Ink.soft, 20.dp) { model.stopPicking() }
    }
}

/** The value all songs share, or null when they differ. */
private fun <T> List<Track>.shared(of: (Track) -> T): T? = map(of).distinct().singleOrNull()

/** Titles for one song, and the other details for one or many. Only the library changes, never the music file. */
@Composable
fun EditDetails(tracks: List<Track>) {
    val model = LocalModel.current
    val one = tracks.singleOrNull()
    fun was(of: (Track) -> String?) = tracks.shared(of).orEmpty()
    val before = remember { listOf(one?.title.orEmpty(), was { it.artist }.let { if (it == "Unknown artist") "" else it }, was { it.album }, was { it.albumArtist }, was { it.genre }, was { it.year?.toString() }) }
    var now by remember { mutableStateOf(before) }
    fun set(i: Int, v: String) { now = now.toMutableList().also { it[i] = v } }
    Head(if (one != null) "Edit song details" else "Edit ${tracks.size} songs", (if (one == null) "What you leave empty stays as it is for each song. " else "") + "This changes how songs look in Lucy. The music files are not touched.")
    Column(Modifier.padding(horizontal = 20.dp)) {
        for ((i, name) in listOf("Song", "Artist", "Album", "Album artist", "Genre", "Year").withIndex()) {
            if (i == 0 && one == null) continue
            Label(name, Type.small, Ink.faint, Modifier.padding(top = 10.dp, bottom = 5.dp))
            val mixed = one == null && before[i].isEmpty() && tracks.map { t -> when (i) { 1 -> t.artist; 2 -> t.album; 3 -> t.albumArtist; 4 -> t.genre; else -> t.year } }.distinct().size > 1
            Field(now[i], if (mixed) "Different for each" else if (i == 5) "Year" else name, action = if (i == 5) ImeAction.Done else ImeAction.Next) { v -> set(i, if (i == 5) v.filter(Char::isDigit).take(4) else v) }
            if (i == 1 && one != null && now[1].isNotBlank()) QuietButton("Swap song and artist", R.drawable.ic_arrow_up_down, Modifier.padding(top = 10.dp)) { now = now.toMutableList().also { it[0] = now[1]; it[1] = cleanTitle(now[0]) } }
        }
        MainButton("Save", modifier = Modifier.padding(vertical = 18.dp), enabled = one == null || now[0].isNotBlank()) {
            // For one song an emptied field is meant. For many it only says that nothing was typed.
            fun changed(i: Int) = now[i].trim() != before[i] && (one != null || now[i].isNotBlank())
            model.library.edit(tracks.mapTo(HashSet()) { it.id }) { t ->
                t.copy(
                    title = if (one != null && changed(0)) now[0].trim() else t.title,
                    artist = if (changed(1)) now[1].trim().ifEmpty { "Unknown artist" } else t.artist,
                    album = if (changed(2)) now[2].trim() else t.album,
                    albumArtist = if (changed(3)) now[3].trim().ifEmpty { null } else t.albumArtist,
                    genre = if (changed(4)) now[4].trim().ifEmpty { null } else t.genre,
                    year = if (changed(5)) now[5].toIntOrNull() else t.year,
                    namesByHand = true,
                )
            }
            model.stopPicking()
            model.sheet = null
        }
    }
}

// ---- Smart playlists ----

fun SmartPlaylist.describe(): String = listOfNotNull(
    "Favorites".takeIf { liked }, "Lossless".takeIf { lossless }, artist.ifBlank { null }, genre.ifBlank { null },
    when { fromYear != null && toYear != null -> "$fromYear to $toYear"; fromYear != null -> "Since $fromYear"; toYear != null -> "Until $toYear"; else -> null },
    addedDays?.let { "Added in $it days" }, restedDays?.let { "Not played for $it days" },
    if (maxPlays == 0) "Never played" else minPlays?.let { "$it plays or more" }, limit?.let { "At most $it" },
).joinToString("  ·  ").ifEmpty { "All songs" }

@Composable
private fun <T> Rule(name: String, options: List<Pair<T, String>>, value: T, change: (T) -> Unit) {
    Label(name, Type.small, Ink.faint, Modifier.padding(start = 20.dp, top = 14.dp, bottom = 6.dp))
    val all = if (options.any { it.first == value }) options else options + (value to "$value")
    Choices(all, all.first { it.first == value }, { it.second }) { change(it.first) }
}

@Composable
fun Rules(list: SmartPlaylist?) {
    val model = LocalModel.current
    val data by model.library.store.state.collectAsState()
    var p by remember { mutableStateOf(list ?: SmartPlaylist(UUID.randomUUID().toString(), "")) }
    val count = remember(p, data.tracks) { p.fill(data.tracks, model.app.listening.value, System.currentTimeMillis()).size }
    Head(if (list == null) "New smart playlist" else "Change the rules", "It fills itself with every song that fits all of these.")
    Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Field(p.name, "Name", action = ImeAction.Next) { p = p.copy(name = it) }
        Field(p.artist, "Artist contains", action = ImeAction.Next) { p = p.copy(artist = it) }
        Field(p.genre, "Genre contains", action = ImeAction.Next) { p = p.copy(genre = it) }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Field(p.fromYear?.toString().orEmpty(), "From year", Modifier.weight(1f), action = ImeAction.Next) { v -> p = p.copy(fromYear = v.filter(Char::isDigit).take(4).toIntOrNull()) }
            Field(p.toYear?.toString().orEmpty(), "To year", Modifier.weight(1f), action = ImeAction.Done) { v -> p = p.copy(toYear = v.filter(Char::isDigit).take(4).toIntOrNull()) }
        }
    }
    Rule("Added", listOf(null to "Any time", 7 to "Last week", 30 to "Last 30 days", 90 to "Last 90 days", 365 to "Last year"), p.addedDays) { p = p.copy(addedDays = it) }
    Rule("Not played for", listOf(null to "Doesn't matter", 7 to "A week", 30 to "A month", 90 to "3 months", 365 to "A year"), p.restedDays) { p = p.copy(restedDays = it) }
    Rule("Plays", listOf(null to "Doesn't matter", 0 to "Never", 1 to "1 or more", 3 to "3 or more", 5 to "5 or more", 10 to "10 or more", 25 to "25 or more"), if (p.maxPlays == 0) 0 else p.minPlays) {
        p = p.copy(minPlays = it?.takeIf { n -> n > 0 }, maxPlays = if (it == 0) 0 else null)
    }
    Rule("Order", SortBy.entries.map { it to it.label }, p.sort) { p = p.copy(sort = it) }
    Rule("Length", listOf(null to "All that fit", 25 to "25 songs", 50 to "50 songs", 100 to "100 songs"), p.limit) { p = p.copy(limit = it) }
    Spacer(Modifier.heightIn(min = 8.dp))
    SwitchRow("Only favorites", "Songs with a heart.", p.liked) { p = p.copy(liked = it) }
    SwitchRow("Only lossless", "FLAC and other lossless files.", p.lossless) { p = p.copy(lossless = it) }
    Row(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        MainButton("Save", enabled = p.name.isNotBlank()) {
            val done = p.copy(name = p.name.trim(), artist = p.artist.trim(), genre = p.genre.trim())
            model.library.saveSmart(done)
            model.sheet = null
            if (list == null) model.open(Detail.OfRules(done.id))
        }
        Label(if (count == 1) "1 song fits" else "$count songs fit", Type.small, Ink.soft, Modifier.padding(start = 14.dp))
    }
}

// ---- Earlier queues ----

@Composable
fun Queues() {
    val model = LocalModel.current
    val saved by model.app.queues.state.collectAsState()
    val now by model.now.collectAsState()
    Head("Earlier queues", "Each one goes on where you left it. Lucy keeps the last 12, and the pinned ones for good.")
    if (!now.video && now.queue.size > 1) QuietButton("Keep the queue that is playing", R.drawable.ic_pin, Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp)) { model.keepNow(); model.app.message("Kept") }
    val rows = saved.list.sortedByDescending { it.at }.mapNotNull { q -> (q.mediaIds.getOrNull(q.index) ?: q.mediaIds.firstOrNull())?.let(model.library::find)?.let { q to it } }
    if (rows.isEmpty()) Label("When you start another list, the one before it shows up here.", Type.body, Ink.soft, Modifier.padding(20.dp), lines = 3)
    for ((q, t) in rows) Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Go on with this queue") { model.resume(q); model.sheet = null }.padding(start = 20.dp, top = 7.dp, bottom = 7.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Cover(t, Modifier.size(46.dp), 6.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Label(t.title, Type.row)
            Label("${q.index + 1} of ${q.mediaIds.size}, at ${app.lucy.core.formatTime(q.position)}  ·  ${android.text.format.DateUtils.getRelativeTimeSpanString(q.at)}", Type.small, Ink.soft)
        }
        IconAction(R.drawable.ic_pin, if (q.kept) "Don't keep" else "Keep", if (q.kept) accent else Ink.faint, 18.dp) { model.app.queues.update { l -> l.copy(list = l.list.map { if (it.id == q.id) it.copy(kept = !it.kept) else it }) } }
        IconAction(R.drawable.ic_trash_2, "Delete this queue", Ink.faint, 18.dp) { model.app.queues.update { l -> l.copy(list = l.list.filter { it.id != q.id }) } }
    }
}

// ---- Earphones ----

@Composable
fun FindEarphones() {
    val model = LocalModel.current
    val connected = model.app.output.current.takeIf { it.profileId != "speaker" }?.name
    var query by remember { mutableStateOf("") }
    val all by produceState<List<Earphone>?>(null) { value = withContext(Dispatchers.IO) { model.app.earphones } }
    val found = remember(all, query) { all?.let { searchEarphones(it, query) }.orEmpty() }
    Head("Your earphones", "Pick your model and Lucy corrects its sound with real measurements from the AutoEq project." + if (connected != null) " It is used by itself whenever $connected connects." else "")
    Column(Modifier.padding(horizontal = 20.dp)) {
        Field(query, "Model, like Galaxy Buds2 or HD 600", icon = R.drawable.ic_search) { query = it }
        if (query.isNotBlank() && all != null && found.isEmpty()) Label("Nobody has published a measurement of that one, so Lucy won't pretend to have it. Tune it by ear instead: five short questions while your music plays.", Type.body, Ink.soft, Modifier.padding(top = 14.dp), lines = 6)
        else if (query.isNotBlank() && all == null) Label("Reading the list…", Type.body, Ink.faint, Modifier.padding(top = 14.dp))
        else if (query.isBlank()) Label("Many local and newer earbuds were never measured. Those you can tune by ear.", Type.body, Ink.soft, Modifier.padding(top = 14.dp), lines = 3)
        QuietButton("Tune by ear", R.drawable.ic_ear, Modifier.padding(vertical = 14.dp)) { model.sheet = Sheet.Tune }
    }
    for (e in found) Pick(e.name, "Measured by ${e.source}", false) {
        model.saveHeadphones(e.name, "Measured by ${e.source}", e.eq)
        model.sheet = null
        model.app.message("${e.name} is set up. Compare with Raw and EQ.")
    }
}

/** Five questions, each answered by ear while the music plays. */
@Composable
fun TuneByEar() {
    val model = LocalModel.current
    val now by model.now.collectAsState()
    val before = remember { model.app.settings.value }
    var picks by remember { mutableStateOf(emptyList<Int>()) }
    var pick by remember { mutableStateOf(1) }
    var done by remember { mutableStateOf(false) }
    val step = picks.size
    val last = step == TUNE_STEPS.size
    val heard = tuned(if (last) picks else picks + pick)
    val out = model.app.output.current
    var name by remember { mutableStateOf(if (out.profileId == "speaker") "" else out.name) }
    val sounding = now.playing && !now.video && !now.clip

    fun put(eq: EqSettings) = model.app.settings.update { s -> s.copy(tuned = true, profiles = s.profiles.map { if (it.id == before.activeProfile) it.copy(eq = eq) else it }) }
    fun restore() = model.app.settings.update { s -> s.copy(tuned = before.tuned, profiles = s.profiles.map { p -> if (p.id == before.activeProfile) p.copy(eq = before.profile.eq) else p }) }
    LaunchedEffect(heard) { put(heard) }
    DisposableEffect(Unit) { onDispose { if (!done) restore() } }

    Head(if (last) "How does it sound?" else TUNE_STEPS[step].question, if (last) "Compare it with Raw. Then give it a name, and Lucy remembers it for these earphones." else "${step + 1} of ${TUNE_STEPS.size}. ${TUNE_STEPS[step].listen}")
    if (!sounding) Column(Modifier.padding(horizontal = 20.dp)) {
        Label("Put your earphones in and play a song you know well. You'll hear every answer at once.", Type.body, Ink.soft, lines = 3)
        val t = now.track
        MainButton(if (t != null && !now.video && !now.clip) "Play ${t.title}" else "Play a song", R.drawable.ic_play, Modifier.padding(vertical = 14.dp)) {
            if (t != null && !now.video && !now.clip) model.toggle() else { val own = model.library.store.value.tracks.filter { it.uri != null }.ifEmpty { model.library.demoTracks() }.shuffled(); model.play(own[0], own) }
        }
    }
    if (last) Column(Modifier.padding(horizontal = 20.dp)) {
        val s by model.settings.collectAsState()
        AbSwitch(s.tuned) { on -> model.app.settings.update { it.copy(tuned = on) } }
        Field(name, "Name, like Vention Loopjoy", Modifier.padding(top = 14.dp), action = ImeAction.Done) { name = it }
        if (out.profileId == "speaker") Label("No earphones are connected now, so Lucy can't switch to this by itself later. You can still pick it under Output profile.", Type.small, Ink.faint, Modifier.padding(top = 8.dp), lines = 3)
    } else for ((i, o) in TUNE_STEPS[step].options.withIndex()) Pick(o.first, null, pick == i) { pick = i }
    Row(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (step > 0) QuietButton("Back") { pick = picks.last(); picks = picks.dropLast(1) }
        MainButton(if (last) "Save" else "Next") {
            if (!last) { picks = picks + pick; pick = 1 } else {
                done = true
                restore()
                model.saveHeadphones(name, "Tuned by ear", tuned(picks))
                model.sheet = null
                model.app.message("Saved. Fine-tune it any time in the EQ tab.")
            }
        }
    }
}

// ---- TV and speakers ----

@Composable
fun CastTo() {
    val model = LocalModel.current
    val cast = model.app.cast
    val devices by cast.devices.collectAsState()
    val on by cast.playingOn.collectAsState()
    val searching by produceState(true) { delay(12_000); value = false }
    DisposableEffect(Unit) { cast.search(true); onDispose { cast.search(false) } }
    Head("Play on a TV or speaker", "Chromecast, Android TV and speakers with Google Cast on the same Wi-Fi. The EQ, crossfade and speed only work on the phone.")
    if (!cast.possible) { Label("This phone has no Google Play services, and casting needs them.", Type.body, Ink.soft, Modifier.padding(20.dp), lines = 3); return }
    on?.let { name -> Pick(name, "Playing here now", true) {}; QuietButton("Back to this phone", R.drawable.ic_smartphone, Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) { cast.disconnect(); model.sheet = null } }
    for (d in devices) if (d.name != on) Pick(d.name, d.note, false) { cast.connect(d.id); model.sheet = null; model.app.message("Connecting to ${d.name}") }
    if (devices.isEmpty() && on == null) Label(if (searching) "Looking around…" else "Nothing found yet. Check that the TV or speaker is on and on the same Wi-Fi as this phone.", Type.body, Ink.soft, Modifier.padding(20.dp), lines = 3)
}

// ---- Speed and translation ----

@Composable
fun SpeedAndPitch() {
    val model = LocalModel.current
    val s by model.settings.collectAsState()
    Head("Speed and pitch", "Changing the speed keeps the pitch, and the other way round. It stays on for every song until you reset it.")
    LineSlider("Speed", "", s.speed, range = 0.5f..2f, text = { "%.2f×".format(java.util.Locale.ROOT, it) }, step = 0.05f, zero = 1f) { v -> model.app.settings.update { it.copy(speed = v) } }
    LineSlider("Pitch", "In semitones", s.pitch, range = -6f..6f, text = { if (abs(it) < 0.05f) "0" else "%+.1f".format(java.util.Locale.ROOT, it) }, step = 0.5f) { v -> model.app.settings.update { it.copy(pitch = v) } }
    Row(Modifier.padding(horizontal = 20.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (v in listOf(0.75f, 1.25f, 1.5f)) Choice("$v×", abs(s.speed - v) < 0.01f) { model.app.settings.update { it.copy(speed = v) } }
        QuietButton("Reset") { model.app.settings.update { it.copy(speed = 1f, pitch = 0f) } }
    }
}

@Composable
fun TranslateLyrics() {
    val model = LocalModel.current
    val s by model.settings.collectAsState()
    Head("Lyrics in your language", "Shown under each line. Google Translate gets the words of the lyrics, nothing else, and each translation is kept for offline.")
    Pick("No translation", null, s.translateTo.isEmpty()) { model.translateTo("") }
    for ((id, name) in Translator.LANGUAGES) Pick(name, null, s.translateTo == id) { model.translateTo(id) }
    SwitchRow("English letters", "Hindi and Nepali lyrics the way you'd type them, like \"tum hi ho\". Works offline.", s.latinLyrics) { on -> model.app.settings.update { it.copy(latinLyrics = on) } }
}
