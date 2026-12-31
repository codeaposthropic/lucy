package app.lucy.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings as SystemSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.lucy.R
import app.lucy.core.FileFate
import app.lucy.core.quality
import app.lucy.data.leaving

/** Shows Android's trash question, and uses the trash by itself once Android allows that. */
@Composable
fun TrashHost() {
    val model = LocalModel.current
    val finder = model.app.duplicates
    val question by finder.question.collectAsState()
    val busy by finder.busy.collectAsState()
    val data by model.library.store.state.collectAsState()
    var unasked by remember { mutableStateOf(false) }
    val answer = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { finder.answered(it.resultCode == android.app.Activity.RESULT_OK) }
    LifecycleResumeEffect(Unit) { unasked = finder.unasked; onPauseOrDispose { unasked = false } }
    LaunchedEffect(question) { question?.let { finder.question.value = null; answer.launch(IntentSenderRequest.Builder(it.intentSender).build()) } }
    LaunchedEffect(unasked, busy, data.leaving.size) { if (unasked && !busy && data.leaving.isNotEmpty()) finder.trash() }
}

private fun duplicates(n: Int) = if (n == 1) "1 duplicate" else "$n duplicates"

/** Says that songs were taken out, and offers to delete their files. */
@Composable
fun DuplicateCard(modifier: Modifier = Modifier) {
    val model = LocalModel.current
    val finder = model.app.duplicates
    val data by model.library.store.state.collectAsState()
    val n = data.leaving.size
    if (n == 0 || finder.unasked) return
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink.surface).padding(start = 16.dp, top = 8.dp, end = 4.dp, bottom = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Label("Removed ${duplicates(n)}", Type.row)
                Label("The better copy stayed. Delete the extra ${if (n == 1) "file" else "files"} from your phone too? Android keeps deleted files in its trash for about 30 days.", Type.small, Ink.soft, lines = 4)
            }
            IconAction(R.drawable.ic_x, "Keep the files", Ink.soft, 18.dp) { finder.keepFiles() }
        }
        Row(Modifier.padding(top = 8.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            QuietButton(if (n == 1) "Delete file" else "Delete files", R.drawable.ic_trash_2) { finder.trash() }
            QuietButton("See them") { model.sheet = Sheet.Removed }
        }
    }
}

@SuppressLint("InlinedApi")
@Composable
fun DuplicateSettings() {
    val model = LocalModel.current
    val context = LocalContext.current
    val finder = model.app.duplicates
    val s by model.settings.collectAsState()
    val data by model.library.store.state.collectAsState()
    var unasked by remember { mutableStateOf(finder.unasked) }
    LifecycleResumeEffect(Unit) { unasked = finder.unasked; onPauseOrDispose {} }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) model.app.message("Lucy needs access to your music for that")
        else runCatching { context.startActivity(Intent(SystemSettings.ACTION_REQUEST_MANAGE_MEDIA, Uri.parse("package:${context.packageName}"))) }.onFailure { model.app.message("This phone has no such setting") }
    }
    val n = data.removed.size
    SectionTitle("Duplicate songs", note = if (n == 0) "None removed so far." else "${duplicates(n)} removed.")
    SwitchRow("Remove duplicates", "When two files have the same title and artist and sound the same, the better one stays. It keeps your likes and playlists.", s.autoDuplicates) { on -> model.app.settings.update { it.copy(autoDuplicates = on) } }
    if (s.autoDuplicates && Build.VERSION.SDK_INT >= 31) {
        if (unasked) Label("Extra files go to the phone's trash without asking.", Type.small, Ink.faint, Modifier.padding(horizontal = 20.dp, vertical = 4.dp), lines = 2)
        else {
            Label("Android asks before Lucy deletes a file. To skip that, let Lucy manage media in Android's settings.", Type.small, Ink.faint, Modifier.padding(horizontal = 20.dp, vertical = 4.dp), lines = 3)
            QuietButton("Delete without asking", R.drawable.ic_trash_2, Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) { permission.launch(app.lucy.data.DuplicateFinder.READ) }
        }
    }
    if (n > 0) QuietButton("See removed songs", R.drawable.ic_list_music, Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) { model.sheet = Sheet.Removed }
}

@Composable
fun RemovedSongs() {
    val model = LocalModel.current
    val data by model.library.store.state.collectAsState()
    Label("Removed duplicates", Type.title, modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp))
    if (data.removed.isEmpty()) Label("Nothing here.", Type.body, Ink.soft, Modifier.padding(20.dp))
    for (r in data.removed.take(300)) Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Cover(r.track, Modifier.size(46.dp), 7.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Label(r.track.title, Type.row)
            Label("${r.track.artist}  ·  ${quality(r.track)}", Type.small, Ink.soft)
            Label(when (r.file) { FileFate.TRASHED -> "File in the phone's trash"; else -> "File still on this phone" }, Type.small, Ink.faint)
        }
        QuietButton("Bring back") { model.app.duplicates.restore(r) }
    }
}
