package app.lucy.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
    LaunchedEffect(Unit) { repo.refreshIfOld() }
    LaunchedEffect(screen) {
        screen?.let { repo.screen.value = null; signIn.launch(IntentSenderRequest.Builder(it.intentSender).build()) }
    }

    when (val s = state) {
        ForYouState.SignedOut -> Column(Modifier.padding(horizontal = 20.dp).padding(top = 20.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink.surface).padding(18.dp)) {
            Label("Songs picked for you", Type.title)
            Label("Connect the Google account you use for YouTube. Lucy reads your likes and subscriptions, and can't change anything there. Artist names go to Deezer to find similar songs.", Type.body, Ink.soft, Modifier.padding(top = 6.dp, bottom = 16.dp), lines = 6)
            MainButton("Connect YouTube", R.drawable.ic_link) { repo.connect() }
        }
        ForYouState.Loading -> { SectionTitle("For you"); Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = accent, strokeWidth = 2.5.dp) } }
        is ForYouState.Failed -> Empty(s.title, s.help, R.drawable.ic_circle_alert) {
            if (s.signIn) QuietButton("Sign in", R.drawable.ic_link) { repo.connect() } else QuietButton("Try again", R.drawable.ic_refresh_cw) { repo.refresh() }
        }
        is ForYouState.Ready -> {
            if (s.songs.isEmpty) Empty("Nothing to go on yet", "Like some music videos on YouTube or follow a few artists, then refresh.", R.drawable.ic_music) { QuietButton("Refresh", R.drawable.ic_refresh_cw) { repo.refresh() } }
            else {
                Shelf("For you", "New songs based on your YouTube likes", s.songs.picks)
                Shelf("From channels you follow", "Newest music first", s.songs.uploads)
                Shelf("Liked on YouTube", null, s.songs.liked)
            }
            androidx.compose.foundation.layout.Row(Modifier.padding(start = 20.dp, top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!s.songs.isEmpty) QuietButton("Refresh", R.drawable.ic_refresh_cw) { repo.refresh() }
                QuietButton("Disconnect", tint = Ink.soft) { repo.disconnect() }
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
