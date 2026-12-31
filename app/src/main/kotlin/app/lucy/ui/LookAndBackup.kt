package app.lucy.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.lucy.R
import app.lucy.core.ArtColor
import app.lucy.data.Backup
import app.lucy.data.Importer
import app.lucy.data.Look
import kotlinx.coroutines.launch
import java.io.IOException
import java.text.DateFormat
import java.time.LocalDate
import java.util.Date

@Composable
fun LookSettings() {
    val model = LocalModel.current
    val s by model.settings.collectAsState()
    SectionTitle("Look", note = if (s.color == null) "The colour follows the cover of the song." else "One colour everywhere.")
    Choices(Look.entries, s.look, { it.label }) { l -> model.app.settings.update { it.copy(look = l) } }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Choice("From the cover", s.color == null, Modifier.padding(horizontal = 6.dp)) { model.app.settings.update { it.copy(color = null) } }
        for ((name, rgb) in COLORS) {
            val on = s.color == rgb
            val shown = Color(0xFF000000 or (if (Ink.light) ArtColor.onLight(rgb) else rgb).toLong())
            Box(Modifier.size(48.dp).clip(CircleShape).selectable(on, role = Role.RadioButton) { model.app.settings.update { it.copy(color = rgb) } }.semantics { contentDescription = name }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(38.dp).border(2.dp, if (on) shown else Color.Transparent, CircleShape), contentAlignment = Alignment.Center) { Box(Modifier.size(28.dp).clip(CircleShape).background(shown)) }
            }
        }
    }
}

@Composable
fun BackupSettings() {
    val model = LocalModel.current
    val app = model.app
    val s by model.settings.collectAsState()
    val data by model.library.store.state.collectAsState()
    var busy by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<String?>(null) }
    // The work goes on when this page is left, because half a restore helps nobody.
    fun run(what: String, work: suspend () -> String) {
        busy = what
        result = null
        app.scope.launch {
            val said = try { work() } catch (e: Backup.NewerBackup) { "That backup was made by a newer Lucy. Update this one first." } catch (e: IOException) { if (what == RESTORING) "That file isn't a backup of Lucy, or it is damaged. Nothing was changed." else "Couldn't write the backup there. Try another place." }
            result = said
            busy = null
            app.message(said)
        }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri -> if (uri != null) run("Saving…") { app.backup.save(uri); "Backup saved" } }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) run(RESTORING) {
            val r = app.backup.restore(uri)
            "Restored ${songs(r.songs)} and ${r.playlists} ${if (r.playlists == 1) "playlist" else "playlists"}." + if (r.missing > 0) " ${songs(r.missing)} still need their file. Copy your music to this phone and import it." else ""
        }
    }
    val zips = arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")
    // With the permission Lucy finds the music on this phone by herself. Without it the lists still come back.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { open.ask(model, zips) }
    SectionTitle("Backup", note = if (s.lastBackup > 0) "Last one: ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(s.lastBackup))}." else "Playlists, likes, names, covers, lyrics, stats and settings in one file. Your music files are not in it.")
    Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        MainButton(busy ?: "Save a backup", R.drawable.ic_archive, enabled = busy == null && data.tracks.isNotEmpty() || busy == null && data.playlists.isNotEmpty()) { save.ask(model, "Lucy backup ${LocalDate.now()}.zip") }
        if (busy == null) QuietButton("Restore", R.drawable.ic_archive_restore) { permission.launch(Importer.PERMISSION) }
    }
    Label(result ?: "Keep it in Drive or on a computer. Restoring adds to what is here and removes nothing.", Type.small, if (result != null) accent else Ink.faint, Modifier.padding(horizontal = 20.dp, vertical = 8.dp), lines = 4)
}

private const val RESTORING = "Restoring…"
