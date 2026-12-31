package app.lucy.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import app.lucy.R
import app.lucy.core.Track
import app.lucy.data.ForYouState

/** Songs picked from the owner's YouTube likes and subscriptions. */
@Composable
fun ForYouSection() {
    val model = LocalModel.current
    val repo = model.app.forYou
    val state by repo.state.collectAsState()
    val screen by repo.screen.collectAsState()
    val signIn = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { repo.screenClosed(it.data) }
    val spotify by repo.spotify.state.collectAsState()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(repo::importSpotify) }
    val addSpotify = { pick.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/json", "application/octet-stream")) }
    LaunchedEffect(Unit) { repo.refreshIfOld() }
    LaunchedEffect(screen) {
        screen?.let { repo.screen.value = null; signIn.launch(IntentSenderRequest.Builder(it.intentSender).build()) }
    }

    when (val s = state) {
        ForYouState.SignedOut -> Column(Modifier.padding(horizontal = 20.dp).padding(top = 20.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink.surface).padding(18.dp)) {
            Label("Songs picked for you", Type.title)
            Label("Connect the Google account you use for YouTube. Lucy reads your likes and subscriptions, and can't change anything there. Artist names go to Deezer to find similar songs.", Type.body, Ink.soft, Modifier.padding(top = 6.dp, bottom = 16.dp), lines = 6)
            MainButton("Connect YouTube", R.drawable.ic_link) { repo.connect() }
            Label("Or bring your likes and dislikes from Spotify. Ask for your account data at spotify.com/account/privacy, then pick the ZIP file they send you.", Type.body, Ink.soft, Modifier.padding(top = 20.dp, bottom = 12.dp), lines = 6)
            QuietButton("Add Spotify file", R.drawable.ic_folder_plus, onClick = addSpotify)
        }
        ForYouState.Loading -> { SectionTitle("For you"); Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = accent, strokeWidth = 2.5.dp) } }
        is ForYouState.Failed -> Empty(s.title, s.help, R.drawable.ic_circle_alert) {
            if (s.signIn) FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                QuietButton("Sign in", R.drawable.ic_link) { repo.connect() }
                if (spotify.isEmpty) QuietButton("Add Spotify file", R.drawable.ic_folder_plus, onClick = addSpotify)
            } else QuietButton("Try again", R.drawable.ic_refresh_cw) { repo.refresh() }
        }
        is ForYouState.Ready -> {
            if (s.songs.isEmpty) Empty("Nothing to go on yet", "Like some music videos on YouTube, follow a few artists or add your Spotify file, then refresh.", R.drawable.ic_music) { QuietButton("Refresh", R.drawable.ic_refresh_cw) { repo.refresh() } }
            else {
                Shelf("For you", if (spotify.isEmpty) "New songs based on your YouTube likes" else if (repo.youtube) "New songs based on your YouTube and Spotify likes" else "New songs based on your Spotify likes", s.songs.picks)
                Shelf("From channels you follow", "Newest music first", s.songs.uploads)
                Shelf("Liked on YouTube", null, s.songs.liked)
                Shelf("Liked on Spotify", "${spotify.liked.size} likes. ${spotify.bannedTracks.size + spotify.bannedArtists.size} dislikes are kept out of For you.", s.songs.spotify)
            }
            FlowRow(Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!s.songs.isEmpty) QuietButton("Refresh", R.drawable.ic_refresh_cw) { repo.refresh() }
                if (repo.youtube) QuietButton("Disconnect YouTube", tint = Ink.soft) { repo.disconnect() } else QuietButton("Connect YouTube", R.drawable.ic_link) { repo.connect() }
                QuietButton(if (spotify.isEmpty) "Add Spotify file" else "Update Spotify file", R.drawable.ic_folder_plus, onClick = addSpotify)
                if (!spotify.isEmpty) QuietButton("Remove Spotify", tint = Ink.soft) { repo.removeSpotify() }
            }
        }
    }
}

@Composable
private fun Shelf(name: String, note: String?, songs: List<Track>) {
    if (songs.isEmpty()) return
    val model = LocalModel.current
    SectionTitle(name, note = note)
    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        items(songs, key = { it.id }) { t ->
            Column(Modifier.width(138.dp).clip(RoundedCornerShape(8.dp)).combinedClickable(onClickLabel = "Play the full song on YouTube", onLongClickLabel = "More", onLongClick = { model.sheet = Sheet.TrackMenu(t) }) { model.playVideo(t, songs) }) {
                Cover(t, Modifier.fillMaxWidth())
                Label(t.title, Type.row, modifier = Modifier.padding(top = 8.dp))
                Label(t.artist, Type.small, Ink.soft)
            }
        }
    }
}
