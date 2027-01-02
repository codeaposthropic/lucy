package app.lucy

import android.app.SearchManager
import android.content.Intent
import android.os.Bundle
import android.provider.MediaStore
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.lucy.ui.DiscoverScreen
import app.lucy.ui.EqScreen
import app.lucy.ui.FloatingVideo
import app.lucy.ui.FullScreenVideo
import app.lucy.ui.Glyph
import app.lucy.ui.GoogleSignInHost
import app.lucy.ui.HomeScreen
import app.lucy.ui.Ink
import app.lucy.ui.Label
import app.lucy.ui.LibraryScreen
import app.lucy.ui.LocalModel
import app.lucy.ui.LucyModel
import app.lucy.ui.LucyTheme
import app.lucy.ui.MiniPlayer
import app.lucy.ui.PickBar
import app.lucy.ui.PlayerScreen
import app.lucy.ui.Sheets
import app.lucy.ui.SyncScreen
import app.lucy.ui.Tab
import app.lucy.ui.TrashHost
import app.lucy.ui.Type
import app.lucy.ui.accent
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

class MainActivity : ComponentActivity() {
    private val model by viewModels<LucyModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        setContent { LucyRoot(model) }
        if (savedInstanceState == null) receive(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    private fun receive(intent: Intent) {
        if (intent.action == MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) return model.playSaid(intent.getStringExtra(SearchManager.QUERY).orEmpty())
        if (intent.action != Intent.ACTION_SEND) return
        model.sharedLink = intent.getStringExtra(Intent.EXTRA_TEXT)
        model.tab = Tab.SYNC
        model.playerOpen = false
    }

    override fun onStart() {
        super.onStart()
        model.app.newSongs.look()
        model.app.mixes.look()
    }

    override fun onStop() {
        // YouTube only allows its player to run while it can be seen.
        if (model.now.value.video) model.video.pause()
        super.onStop()
    }
}

@Composable
fun LucyRoot(model: LucyModel) {
    val rgb by model.accent.collectAsState()
    val now by model.now.collectAsState()
    val settings by model.settings.collectAsState()
    val activity = androidx.activity.compose.LocalActivity.current
    LaunchedEffect(now.video && now.playing) {
        val window = activity?.window ?: return@LaunchedEffect
        if (now.video && now.playing) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    CompositionLocalProvider(LocalModel provides model) {
        GoogleSignInHost()
        TrashHost()
        LucyTheme(rgb, settings.look, settings.color) {
            val light = Ink.light
            LaunchedEffect(light) {
                val bars = if (light) SystemBarStyle.light(0, 0) else SystemBarStyle.dark(0)
                (activity as? ComponentActivity)?.enableEdgeToEdge(bars, bars)
            }
            val full by model.video.full.collectAsState()
            val layout = remember { booleanArrayOf(false) }
            BoxWithConstraints(Modifier.fillMaxSize().background(Ink.base)) {
                // A full-screen video turns the phone. Changing the layout under it would move the video's page and end it.
                if (full == null) layout[0] = maxWidth >= 840.dp
                if (layout[0]) Wide(model) else Phone(model)
                FullScreenVideo()
            }
        }
    }
}

@Composable
private fun Screen(tab: Tab, padding: PaddingValues) = when (tab) {
    Tab.HOME -> HomeScreen(padding)
    Tab.DISCOVER -> DiscoverScreen(padding)
    Tab.LIBRARY -> LibraryScreen(padding)
    Tab.EQ -> EqScreen(padding)
    Tab.SYNC -> SyncScreen(padding)
}

private fun icon(tab: Tab) = when (tab) {
    Tab.HOME -> R.drawable.ic_house; Tab.DISCOVER -> R.drawable.ic_compass; Tab.LIBRARY -> R.drawable.ic_library; Tab.EQ -> R.drawable.ic_sliders_vertical; Tab.SYNC -> R.drawable.ic_refresh_cw
}

@Composable
private fun Phone(model: LucyModel) {
    val now by model.now.collectAsState()
    val bars = WindowInsets.systemBars.asPaddingValues()
    val mini = if (now.track != null) 68.dp else 0.dp
    BackHandler(model.tab != Tab.HOME) { if (model.picked != null && model.tab == Tab.LIBRARY) model.stopPicking() else if (model.detail != null && model.tab == Tab.LIBRARY) model.back() else model.tab = Tab.HOME }
    Box(Modifier.fillMaxSize()) {
        Screen(model.tab, PaddingValues(top = bars.calculateTopPadding(), bottom = bars.calculateBottomPadding() + 64.dp + mini + 24.dp + if (model.picked != null && model.tab == Tab.LIBRARY) 60.dp else 0.dp))
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            Message(model)
            if (model.tab == Tab.LIBRARY) PickBar(Modifier.padding(horizontal = 10.dp).padding(bottom = 6.dp))
            MiniPlayer(Modifier.padding(horizontal = 10.dp).padding(bottom = 6.dp))
            Row(Modifier.fillMaxWidth().background(Ink.base).padding(bottom = bars.calculateBottomPadding()).height(64.dp)) {
                for (t in Tab.entries) {
                    val on = model.tab == t
                    Column(
                        Modifier.weight(1f).fillMaxHeight().selectable(on, role = Role.Tab) { if (on && t == Tab.LIBRARY) model.details = emptyList(); if (on && t == Tab.DISCOVER) model.artists = emptyList(); model.tab = t },
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                    ) {
                        Glyph(icon(t), if (on) accent else Ink.faint, 22.dp)
                        Label(t.label, Type.small, if (on) Ink.text else Ink.faint, Modifier.padding(top = 4.dp))
                    }
                }
            }
        }
        AnimatedVisibility(model.playerOpen, enter = slideInVertically(tween(340)) { it }, exit = slideOutVertically(tween(260)) { it } + fadeOut(tween(260))) {
            BackHandler { model.playerOpen = false }
            PlayerScreen(docked = false)
        }
        if (model.playerOpen) Box(Modifier.align(Alignment.TopCenter).padding(top = bars.calculateTopPadding() + 48.dp)) { Message(model) }
        FloatingVideo(bars.calculateTopPadding(), bars.calculateBottomPadding() + 64.dp + mini + 14.dp)
        Sheets()
    }
}

/** Tablets, foldables and desktop windows: navigation, content and the player side by side. */
@Composable
private fun Wide(model: LucyModel) {
    val bars = WindowInsets.systemBars.asPaddingValues()
    BackHandler((model.detail != null || model.picked != null) && model.tab == Tab.LIBRARY) { if (model.picked != null) model.stopPicking() else model.back() }
    Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.width(196.dp).fillMaxHeight().background(Ink.surface).padding(top = bars.calculateTopPadding() + 20.dp, start = 10.dp, end = 10.dp)) {
                Label("Lucy", Type.hero, modifier = Modifier.padding(start = 12.dp, bottom = 22.dp))
                for (t in Tab.entries) {
                    val on = model.tab == t
                    Row(
                        Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(10.dp)).background(if (on) Ink.raised else Ink.surface).selectable(on, role = Role.Tab) { model.details = emptyList(); if (on) model.artists = emptyList(); model.tab = t }.padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) { Glyph(icon(t), if (on) accent else Ink.faint, 20.dp); Label(t.label, Type.row, if (on) Ink.text else Ink.soft, Modifier.padding(start = 14.dp)) }
                }
            }
            Box(Modifier.weight(1f).fillMaxHeight()) {
                Screen(model.tab, PaddingValues(top = bars.calculateTopPadding(), bottom = bars.calculateBottomPadding() + 40.dp))
                Column(Modifier.align(Alignment.BottomCenter)) { Message(model); if (model.tab == Tab.LIBRARY) PickBar(Modifier.padding(10.dp)) }
            }
            PlayerScreen(docked = true, Modifier.width(390.dp).fillMaxHeight())
        }
        FloatingVideo(bars.calculateTopPadding(), 20.dp)
        Sheets()
    }
}

@Composable
private fun Message(model: LucyModel) {
    var text by remember { mutableStateOf<String?>(null) }
    var last by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { model.app.messages.collectLatest { text = it; last = it; delay(3600); text = null } }
    AnimatedVisibility(text != null, enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut()) {
        Label(
            last, Type.body, Ink.text,
            Modifier.padding(horizontal = 14.dp, vertical = 8.dp).clip(RoundedCornerShape(12.dp)).background(Ink.line).padding(horizontal = 16.dp, vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }, lines = 3,
        )
    }
}
