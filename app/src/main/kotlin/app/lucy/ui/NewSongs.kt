package app.lucy.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.lucy.R
import app.lucy.data.Importer

/** Whether Lucy may see the music on the phone. Checked again on every return, because it can change in the phone's settings. */
@Composable
private fun mayReadPhone(): Boolean {
    val importer = LocalModel.current.app.importer
    var may by remember { mutableStateOf(importer.mayReadPhone) }
    LifecycleResumeEffect(Unit) { may = importer.mayReadPhone; onPauseOrDispose {} }
    return may
}

@Composable
private fun AllowButton(modifier: Modifier) {
    val model = LocalModel.current
    // After two refusals Android stops asking, and only its settings can change the answer.
    var refused by rememberSaveable { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> refused = !ok; if (ok) model.app.newSongs.look() }
    if (refused) QuietButton("Open phone settings", R.drawable.ic_external_link, modifier) {
        model.app.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", model.app.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } else QuietButton("Allow", R.drawable.ic_smartphone, modifier) { ask.launch(Importer.PERMISSION) }
}

/** Asks once for what automatic adding needs. Shows nothing when it works or was turned down. */
@Composable
fun NewSongsCard(modifier: Modifier = Modifier) {
    val model = LocalModel.current
    val s by model.settings.collectAsState()
    if (!s.autoAdd || s.autoAddAsked || mayReadPhone()) return
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink.surface).padding(start = 16.dp, top = 8.dp, end = 4.dp, bottom = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Label("Let Lucy add new songs by herself", Type.row)
                Label("Android has to let her see the music on this phone. Until then she only checks folders you imported.", Type.small, Ink.soft, lines = 3)
            }
            IconAction(R.drawable.ic_x, "Not now", Ink.soft, 18.dp) { model.app.settings.update { it.copy(autoAddAsked = true) } }
        }
        AllowButton(Modifier.padding(top = 10.dp))
    }
}

@Composable
fun NewSongsSettings() {
    val model = LocalModel.current
    val s by model.settings.collectAsState()
    val may = mayReadPhone()
    SectionTitle("New songs on this phone")
    SwitchRow("Add them by themselves", "Also with Lucy closed, usually within a few minutes. Ringtones, voice notes and songs you removed stay out.", s.autoAdd) { on -> model.app.settings.update { it.copy(autoAdd = on) } }
    if (s.autoAdd && !may) {
        Label("Lucy isn't allowed to see the music on this phone, so she only checks folders you imported.", Type.small, accent, Modifier.padding(horizontal = 20.dp), lines = 3)
        AllowButton(Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
    }
}
