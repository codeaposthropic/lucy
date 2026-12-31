package app.lucy.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import app.lucy.R
import app.lucy.data.ForYouState
import java.security.MessageDigest
import java.text.DateFormat
import java.util.Date

/** Opens Google's own account screen when it asks for one, whichever tab started the sign-in. */
@Composable
fun GoogleSignInHost() {
    val repo = LocalModel.current.app.forYou
    val screen by repo.screen.collectAsState()
    val signIn = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { repo.screenClosed(it.data) }
    LaunchedEffect(screen) {
        screen?.let { repo.screen.value = null; signIn.launch(IntentSenderRequest.Builder(it.intentSender).build()) }
    }
}

/** YouTube and Spotify in one place: whether each is set up, and how to do it. */
@Composable
fun Connections() {
    SectionTitle("Connections", note = "What Lucy uses to pick your For you songs.")
    Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        YouTubeCard()
        SpotifyCard()
    }
}

@Composable
private fun YouTubeCard() {
    val model = LocalModel.current
    val repo = model.app.forYou
    val on by repo.youtube.collectAsState()
    val state by repo.state.collectAsState()
    val problem = state as? ForYouState.Failed
    var steps by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { repo.refreshIfOld() }
    ServiceCard("YouTube", on, if (on) "Connected" else "Not connected") {
        Label(if (on) "Lucy reads your likes and the channels you follow. She can't change anything there." else "Connect the Google account you use for YouTube, and your likes and the channels you follow shape For you.", Type.body, Ink.soft, lines = 4)
        if (problem != null) Label("${problem.title}. ${problem.help}", Type.small, accent, lines = 6)
        Buttons {
            if (!on || problem?.signIn == true) MainButton(if (on) "Sign in again" else "Connect YouTube", R.drawable.ic_link) { repo.connect() }
            if (on) QuietButton("Disconnect", tint = Ink.soft) { repo.disconnect() }
            else QuietButton(if (steps) "Hide the steps" else "First time? See the steps") { steps = !steps }
        }
        if (steps && !on) {
            val context = LocalContext.current
            val print = remember { fingerprint(context) }
            Label("Google only lets in apps it knows, so register Lucy once. It's free.", Type.body, Ink.soft, lines = 3)
            Label("1. Open Google's guide and follow its link to the Personal mode page. Use the account you have on YouTube.", Type.body, lines = 4)
            QuietButton("Open Google's guide", R.drawable.ic_external_link) { model.view("https://support.google.com/cloud/answer/15544987") }
            Label("2. Choose Android, then paste these two.", Type.body, lines = 3)
            Buttons {
                QuietButton("Copy package name") { copy(context, context.packageName); model.app.message("Copied ${context.packageName}") }
                QuietButton("Copy SHA-1") { copy(context, print); model.app.message("Copied the SHA-1 fingerprint") }
            }
            Label("3. In the same project, turn on YouTube Data API v3.", Type.body, lines = 3)
            QuietButton("Open the API page", R.drawable.ic_external_link) { model.view("https://console.cloud.google.com/apis/library/youtube.googleapis.com") }
            Label("4. Come back and tap Connect YouTube. Google can take a few hours to accept a new registration.", Type.body, lines = 4)
        }
    }
}

@Composable
private fun SpotifyCard() {
    val model = LocalModel.current
    val repo = model.app.forYou
    val taste by repo.spotify.state.collectAsState()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(repo::importSpotify) }
    val on = !taste.isEmpty
    ServiceCard("Spotify", on, if (on) "Added" + (if (taste.addedAt > 0) " " + DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(taste.addedAt)) else "") else "Not added") {
        Label(
            if (on) "Likes: ${taste.liked.size}. Dislikes: ${taste.bannedTracks.size + taste.bannedArtists.size}, kept out of For you. This is a copy, so add a new file to bring in newer likes."
            else "Spotify has no live link that shares dislikes, so Lucy reads the file it gives you. Ask for your account data on Spotify's privacy page, then pick the ZIP it sends you.", Type.body, Ink.soft, lines = 6,
        )
        Buttons {
            val choose = { pick.ask(model, arrayOf("application/zip", "application/x-zip-compressed", "application/json", "application/octet-stream")) }
            if (on) QuietButton("Add a newer file", R.drawable.ic_folder_plus, onClick = choose) else MainButton("Add Spotify file", R.drawable.ic_folder_plus, onClick = choose)
            QuietButton("Get the file", R.drawable.ic_external_link) { model.view("https://www.spotify.com/account/privacy/") }
            if (on) QuietButton("Remove", tint = Ink.soft) { repo.removeSpotify() }
        }
    }
}

@Composable
private fun ServiceCard(name: String, on: Boolean, status: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink.surface).padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Label(name, Type.title, modifier = Modifier.weight(1f))
            if (on) Glyph(R.drawable.ic_check, accent, 16.dp)
            Label(status, Type.small, if (on) accent else Ink.faint)
        }
        content()
    }
}

@Composable
private fun Buttons(content: @Composable () -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }

private fun copy(context: Context, text: String) =
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Lucy", text))

/** The key of the official lucy.apk, for the unlikely case that Android does not answer. */
private const val OFFICIAL = "C0:FE:BA:C0:B8:83:8F:14:BA:DB:F6:DF:B8:DE:5B:55:3C:07:98:BC"

/** The SHA-1 of the key this very copy was signed with, so it is right for any build. */
@Suppress("DEPRECATION")
private fun fingerprint(context: Context): String {
    val pm = context.packageManager
    val signature = if (Build.VERSION.SDK_INT >= 28) pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners?.firstOrNull()
    else pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures?.firstOrNull()
    return signature?.let { s -> MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString(":") { "%02X".format(it) } } ?: OFFICIAL
}
