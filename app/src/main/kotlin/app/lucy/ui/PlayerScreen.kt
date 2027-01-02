package app.lucy.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.compose.ui.graphics.lerp
import app.lucy.R
import app.lucy.audio.AudioBus
import app.lucy.core.Lyrics
import app.lucy.core.Track
import app.lucy.core.activeLine
import app.lucy.core.quality
import app.lucy.core.romanise
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun MiniPlayer(modifier: Modifier = Modifier) {
    val model = LocalModel.current
    val now by model.now.collectAsState()
    val track = now.track ?: return
    val position by rememberPosition()
    val a = LocalAccent.current
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink.raised).clickable(onClickLabel = "Open player", role = Role.Button) { model.playerOpen = true },
    ) {
        Row(Modifier.padding(start = 9.dp, top = 8.dp, bottom = 7.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(track, Modifier.size(42.dp), 7.dp)
            Column(Modifier.weight(1f).padding(horizontal = 11.dp)) {
                Label(track.title, Type.row)
                MiniLine(track)
            }
            IconAction(if (now.playing) R.drawable.ic_pause else R.drawable.ic_play, if (now.playing) "Pause" else "Play", size = 23.dp) { model.toggle() }
            IconAction(R.drawable.ic_skip_forward, "Next", size = 21.dp) { model.next() }
        }
        val duration = model.duration()
        val f = if (duration > 0) (position / duration).toFloat().coerceIn(0f, 1f) else 0f
        Box(Modifier.fillMaxWidth().height(2.dp).background(Ink.line)) { Box(Modifier.fillMaxWidth(f).height(2.dp).background(a.color)) }
    }
}

/** Second row of the mini player: the line being sung, or the artist when there is none. */
@Composable
private fun MiniLine(track: Track) {
    val line = currentLine()
    AnimatedContent(line.ifEmpty { track.artist }, transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) }, label = "mini") {
        Label(it, Type.small, if (line.isNotEmpty() && it == line) sung else Ink.soft)
    }
}

@Composable
fun currentLine(offset: Int = 0): String {
    val model = LocalModel.current
    val now by model.now.collectAsState()
    val settings by model.settings.collectAsState()
    val state by model.lyrics.collectAsState()
    model.library.store.state.collectAsState().value
    val lyrics = (state as? LyricState.Ready)?.lyrics?.takeIf { it.synced } ?: return ""
    if (model.needsTap(now, lyrics, settings)) return ""
    val position = rememberPosition()
    val index by remember(lyrics, settings, now.mediaId) { derivedStateOf { activeLine(lyrics.lines, model.lyricTime(position.value)) } }
    return lyrics.lines.getOrNull(index + offset)?.text.orEmpty().let { if (settings.latinLyrics) romanise(it) else it }
}

/** The full-screen player on a phone, and the docked right column on a wide screen. */
@Composable
fun PlayerScreen(docked: Boolean, modifier: Modifier = Modifier) {
    val model = LocalModel.current
    val now by model.now.collectAsState()
    val track = now.track
    val scope = rememberCoroutineScope()
    val drop = remember { Animatable(0f) }
    Box(modifier.then(if (docked) Modifier else Modifier.fillMaxSize()).offset { IntOffset(0, drop.value.roundToInt()) }.background(Ink.base).quietClick("Player") {}) {
        Backdrop(track, Modifier.fillMaxSize())
        if (track == null) {
            Empty("Nothing playing", "Pick a song and it shows up here with its lyrics.", R.drawable.ic_music, Modifier.align(Alignment.Center))
            return@Box
        }
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            Column(
                if (docked) Modifier else Modifier.pointerInput(Unit) {
                    detectVerticalDragGestures(
                        onDragEnd = { scope.launch { if (drop.value > size.height * 1.4f || drop.value > 260.dp.toPx()) { model.playerOpen = false; delay(300); drop.snapTo(0f) } else drop.animateTo(0f) } },
                        onDragCancel = { scope.launch { drop.animateTo(0f) } },
                    ) { change, dy -> change.consume(); scope.launch { drop.snapTo((drop.value + dy).coerceAtLeast(0f)) } }
                },
            ) { Header(now, docked) }
            if (now.video) VideoSlot(Modifier.padding(horizontal = 0.dp))
            Box(Modifier.weight(1f)) {
                AnimatedContent(if (now.video && model.panel == Panel.ART) Panel.LYRICS else model.panel, transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(140)) }, label = "panel") {
                    when (it) {
                        Panel.ART -> BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 26.dp), contentAlignment = Alignment.Center) {
                            val side = minOf(maxWidth, maxHeight - 76.dp)
                            Column(Modifier.width(side), horizontalAlignment = Alignment.Start) {
                                val scale by animateFloatAsState(if (now.playing) 1f else 0.95f, tween(320), label = "cover")
                                Cover(track, Modifier.fillMaxWidth().graphicsLayer { scaleX = scale; scaleY = scale }, 12.dp)
                                LivePair(Modifier.padding(top = 14.dp).height(48.dp))
                            }
                        }
                        Panel.LYRICS -> LyricsPanel(track, now)
                        Panel.QUEUE -> QueuePanel(now)
                    }
                }
            }
            Controls(track, now)
        }
    }
}

@Composable
private fun Header(now: Now, docked: Boolean) {
    val model = LocalModel.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (!docked) IconAction(R.drawable.ic_chevron_down, "Close player") { model.playerOpen = false } else Spacer(Modifier.width(12.dp))
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.Center) {
            for ((p, name) in listOf(Panel.ART to if (now.video) "Video" else "Cover", Panel.LYRICS to "Lyrics", Panel.QUEUE to "Queue")) {
                if (now.video && p == Panel.ART) continue
                val on = model.panel == p || now.video && p == Panel.LYRICS && model.panel == Panel.ART
                val color by animateColorAsState(if (on) Ink.text else Ink.soft, label = "tab")
                Box(Modifier.height(48.dp).softClick { model.panel = p }.padding(horizontal = 13.dp), contentAlignment = Alignment.Center) { Label(name, Type.row, color) }
            }
        }
        IconAction(R.drawable.ic_ellipsis_vertical, "More") { now.track?.let { model.sheet = Sheet.TrackMenu(it, playing = true) } }
    }
}

/** Two live lines under the cover, so lyrics are there without opening them. */
@Composable
private fun LivePair(modifier: Modifier) {
    val model = LocalModel.current
    Column(modifier.fillMaxWidth().quietClick("Open lyrics") { model.panel = Panel.LYRICS }) {
        Label(currentLine(), Type.row, sung)
        Label(currentLine(1), Type.body, Ink.soft, Modifier.padding(top = 3.dp))
    }
}

@Composable
private fun Controls(track: Track, now: Now) {
    val model = LocalModel.current
    val settings by model.settings.collectAsState()
    val data by model.library.store.state.collectAsState()
    val castTo by model.app.cast.playingOn.collectAsState()
    val a = LocalAccent.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 26.dp).padding(bottom = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Label(track.title, Type.title)
                Label(track.artist, Type.body, Ink.soft, Modifier.padding(top = 2.dp))
            }
            val liked = remember(data, track.id) { model.library.find(track.id)?.liked == true }
            IconAction(if (liked) R.drawable.ic_heart_filled else R.drawable.ic_heart, if (liked) "Unlike" else "Like", if (liked) a.color else Ink.soft) { model.library.toggleLike(track) }
        }
        Spacer(Modifier.height(8.dp))
        Scrubber(track)
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            IconAction(R.drawable.ic_shuffle, "Shuffle", if (now.shuffled) a.color else Ink.soft, 20.dp, enabled = !now.video) { model.toggleShuffle() }
            IconAction(R.drawable.ic_skip_back, "Previous", size = 27.dp) { model.previous() }
            Box(Modifier.size(66.dp).clip(CircleShape).background(a.color).clickable(role = Role.Button, onClickLabel = if (now.playing) "Pause" else "Play") { model.toggle() }, contentAlignment = Alignment.Center) {
                if (now.loading) CircularProgressIndicator(Modifier.size(26.dp), color = a.ink, strokeWidth = 2.5.dp)
                else androidx.compose.material3.Icon(androidx.compose.ui.res.painterResource(if (now.playing) R.drawable.ic_pause else R.drawable.ic_play), if (now.playing) "Pause" else "Play", Modifier.size(28.dp), tint = a.ink)
            }
            IconAction(R.drawable.ic_skip_forward, "Next", size = 27.dp) { model.next() }
            IconAction(if (now.repeat == Player.REPEAT_MODE_ONE) R.drawable.ic_repeat_1 else R.drawable.ic_repeat, "Repeat", if (now.repeat != Player.REPEAT_MODE_OFF) a.color else Ink.soft, 20.dp, enabled = !now.video) { model.cycleRepeat() }
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).height(48.dp).clickable(role = Role.Button, onClickLabel = "Choose output profile") { model.sheet = Sheet.Devices }, verticalAlignment = Alignment.CenterVertically) {
                Glyph(profileIcon(settings.activeProfile), Ink.soft, 17.dp)
                Column(Modifier.padding(start = 9.dp)) {
                    Label(castTo ?: settings.profile.name, Type.small, if (castTo != null) accent else Ink.soft)
                    Label(if (castTo != null) "Playing over Wi-Fi" else if (now.video) "YouTube sound skips the EQ" else if (now.clip) "30s clip through your EQ" else (if (settings.speed != 1f) "%.2f×  ".format(java.util.Locale.ROOT, settings.speed) else "") + quality(track), Type.mono, Ink.faint)
                }
            }
            if (!now.video && castTo == null) AbSwitch(settings.tuned) { on -> model.app.settings.update { it.copy(tuned = on) } }
            IconAction(R.drawable.ic_moon, "Sleep timer", if (model.app.bus.sleep.collectAsState().value != null) a.color else Ink.soft, 19.dp) { model.sheet = Sheet.Sleep }
            if (!now.video) IconAction(R.drawable.ic_cast, "Play on a TV or speaker", if (castTo != null) a.color else Ink.soft, 19.dp) { model.sheet = Sheet.Cast }
        }
    }
}

/** Same loudness on both sides, so only the tuning changes. */
@Composable
fun AbSwitch(tuned: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) {
    Row(modifier.clip(RoundedCornerShape(9.dp)).background(Ink.raised).padding(3.dp)) {
        for ((on, name) in listOf(false to "Raw", true to "EQ")) {
            val a = LocalAccent.current
            Box(
                Modifier.height(36.dp).widthIn(min = 42.dp).clip(RoundedCornerShape(7.dp)).background(if (tuned == on) a.color else Ink.raised).clickable(role = Role.RadioButton, onClickLabel = if (on) "Tuned EQ" else "Raw flat") { onChange(on) }.padding(horizontal = 9.dp),
                contentAlignment = Alignment.Center,
            ) { Label(name, Type.small, if (tuned == on) a.ink else Ink.soft) }
        }
    }
}

fun profileIcon(id: String) = when (id) {
    "airpods" -> R.drawable.ic_bluetooth; "sony" -> R.drawable.ic_headphones; "dac" -> R.drawable.ic_usb; "speaker" -> R.drawable.ic_smartphone; "iem" -> R.drawable.ic_cable; else -> R.drawable.ic_headphones
}

/** Leaves room for the video, which floats above every screen so that it never has to reload. */
@Composable
private fun VideoSlot(modifier: Modifier) {
    val model = LocalModel.current
    val state by model.video.state.collectAsState()
    Column(modifier) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(androidx.compose.ui.graphics.Color.Black).onGloballyPositioned { VideoStage.slot = it.boundsInRoot() })
        androidx.compose.runtime.DisposableEffect(Unit) { onDispose { VideoStage.slot = null } }
        val c = state.candidates.getOrNull(state.index)
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Label(
                state.error ?: if (c == null) "Finding the full song on YouTube" else "${c.channel}  ·  ${c.title}", Type.small, if (state.error != null) accent else Ink.soft,
                Modifier.weight(1f), lines = 2,
            )
            if (state.candidates.size > 1) Box(Modifier.height(48.dp).softClick { model.video.choose((state.index + 1) % state.candidates.size) }.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                Label("Other version ${state.index + 1}/${state.candidates.size}", Type.small, Ink.text)
            }
        }
    }
}

@Composable
private fun LyricsPanel(track: Track, now: Now) {
    val model = LocalModel.current
    val state by model.lyrics.collectAsState()
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) {
            when (val s = state) {
                is LyricState.Ready -> LyricLines(s.lyrics, now)
                LyricState.Loading, LyricState.Idle -> Label("Looking for lyrics", Type.body, Ink.faint, Modifier.align(Alignment.Center))
                LyricState.None -> Empty("No lyrics found", "YouTube Music and LRCLIB have none for this song. Put a .lrc file with the same name next to the music file and import the folder again.", R.drawable.ic_mic_vocal)
                LyricState.Offline -> Empty("Couldn't look up the lyrics", "Check the connection. Once Lucy has them, they stay on this phone.", R.drawable.ic_wifi_off) { QuietButton("Try again", R.drawable.ic_refresh_cw) { model.loadLyrics(track) } }
            }
            if (state is LyricState.Ready) {
                val settings by model.settings.collectAsState()
                val busy by model.translating.collectAsState()
                Box(Modifier.align(Alignment.BottomEnd).padding(end = 18.dp, bottom = 6.dp).clip(CircleShape).background(Ink.raised)) {
                    if (busy) CircularProgressIndicator(Modifier.padding(14.dp).size(20.dp), color = accent, strokeWidth = 2.dp)
                    else IconAction(R.drawable.ic_languages, "Translate the lyrics", if (settings.translateTo.isNotEmpty() || settings.latinLyrics) accent else Ink.soft, 20.dp) { model.sheet = Sheet.Translate }
                }
            }
        }
        val lyrics = (state as? LyricState.Ready)?.lyrics
        if (lyrics?.synced == true) SyncBar(track, now, lyrics)
    }
}

@Composable
private fun SyncBar(track: Track, now: Now, lyrics: Lyrics) {
    val model = LocalModel.current
    val settings by model.settings.collectAsState()
    val shown by model.video.state.collectAsState()
    val key = remember(now, shown) { model.timingKey(now) }
    // Listening may end while the page is open.
    model.library.store.state.collectAsState().value
    val heard = model.heardMs(key)
    val nudge = settings.nudges[key] ?: heard
    val tap = !now.clip && model.needsTap(now, lyrics, settings)
    Row(Modifier.fillMaxWidth().padding(horizontal = 26.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Label(
            when {
                now.clip && track.id !in settings.clipStarts -> "30s clip. Tap the line you hear."
                now.clip -> "30s clip, aligned"
                tap -> if (now.video) "This video and these lyrics differ in length. Tap the line you hear." else "Your file and these lyrics differ in length. Tap the line you hear."
                key !in settings.nudges && !now.video && model.library.find(key)?.shiftHeard == true -> "Lined up by listening. Out of step? Hold the line you hear."
                nudge == 0 -> "Out of step? Hold the line you hear."
                else -> "Lyrics ${shift(abs(nudge))} ${if (nudge > 0) "sooner" else "later"}"
            },
            Type.small, Ink.soft, Modifier.weight(1f), lines = 2,
        )
        if (!tap) for ((label, by) in listOf("-250" to -250, "0" to null, "+250" to 250)) {
            Box(Modifier.padding(start = 6.dp).height(40.dp).widthIn(min = 46.dp).clip(RoundedCornerShape(9.dp)).background(Ink.raised).clickable(role = Role.Button, onClickLabel = if (by == null) "Reset lyric timing" else "$label milliseconds") { model.nudge(key, by) }.padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
                Label(label, Type.mono, Ink.text)
            }
        }
    }
}

private fun shift(ms: Int) = if (ms < 1000) "$ms ms" else "%.1f s".format(java.util.Locale.ROOT, ms / 1000f)

@Composable
private fun LyricLines(lyrics: Lyrics, now: Now) {
    val model = LocalModel.current
    val settings by model.settings.collectAsState()
    val list = rememberLazyListState()
    val position = rememberPosition()
    model.library.store.state.collectAsState().value
    val aligned = !model.needsTap(now, lyrics, settings)
    val active by remember(lyrics, settings, now.mediaId) { derivedStateOf { if (lyrics.synced && aligned) activeLine(lyrics.lines, model.lyricTime(position.value)) else -1 } }
    val translation by model.translation.collectAsState()
    val texts = remember(lyrics, settings.latinLyrics) { lyrics.lines.map { if (settings.latinLyrics) romanise(it.text) else it.text } }
    var touched by remember { mutableLongStateOf(0L) }
    LaunchedEffect(list) { list.interactionSource.interactions.collect { if (it is DragInteraction.Start) touched = System.currentTimeMillis() } }
    LaunchedEffect(active) {
        // Leave the list alone for a moment after the reader scrolls it.
        if (active < 0 || System.currentTimeMillis() - touched < 3500) return@LaunchedEffect
        val view = list.layoutInfo.viewportEndOffset - list.layoutInfo.viewportStartOffset
        val shown = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == active }
        if (shown != null) list.animateScrollBy(shown.offset - view * 0.34f, tween(420)) else list.animateScrollToItem(active, (-view * 0.34f).toInt())
    }
    LazyColumn(state = list, contentPadding = PaddingValues(top = 24.dp, bottom = 160.dp), modifier = Modifier.fillMaxSize()) {
        itemsIndexed(lyrics.lines) { i, line ->
            val on = i == active
            val color by animateColorAsState(
                when { !lyrics.synced || !aligned -> Ink.text; on -> sung; abs(i - active) <= 1 -> Ink.soft; else -> lerp(Ink.soft, Ink.faint, 0.5f) }, tween(200), label = "line",
            )
            val scale by animateFloatAsState(if (on) 1f else 0.94f, tween(220), label = "scale")
            Column(
                Modifier.fillMaxWidth()
                    .then(if (lyrics.synced) Modifier.quietClick(if (now.clip || !aligned) "Match this line to the song" else "Play from here", "Match this line to the song", { touched = 0; model.lineUp(line.time) }) { touched = 0; model.tapLine(line.time) } else Modifier)
                    .graphicsLayer { scaleX = scale; scaleY = scale; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f) }
                    .padding(horizontal = 26.dp, vertical = if (lyrics.synced) 9.dp else 3.dp),
            ) {
                androidx.compose.material3.Text(texts[i].ifEmpty { if (lyrics.synced) "♪" else "" }, color = color, style = if (lyrics.synced) Type.lyric else Type.row, overflow = TextOverflow.Visible)
                translation[line.text.trim()]?.let { androidx.compose.material3.Text(it, Modifier.padding(top = 2.dp), color = Ink.soft, style = if (lyrics.synced) Type.row else Type.small) }
            }
        }
    }
}

@Composable
private fun QueuePanel(now: Now) {
    val model = LocalModel.current
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (now.index - 1).coerceAtLeast(0))
    val seen = HashMap<String, Int>()
    val rows = remember(now.queue) { now.queue.map { id -> val n = seen.merge(id, 1, Int::plus)!!; "$id#$n" to id } }
    val drag = rememberReorder(list) { from, to -> model.moveInQueue(from, to) }
    val settings by model.settings.collectAsState()
    Column(Modifier.fillMaxSize()) {
    if (!now.video) Row(Modifier.fillMaxWidth().padding(start = 26.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).height(48.dp).clickable(role = Role.Switch) { model.app.settings.update { it.copy(autoplay = !it.autoplay) } }, verticalAlignment = Alignment.CenterVertically) {
            Glyph(R.drawable.ic_infinity, if (settings.autoplay) accent else Ink.faint, 19.dp)
            Label(if (settings.autoplay) "Similar songs follow" else "Stops after the last song", Type.small, Ink.soft, Modifier.padding(start = 10.dp))
        }
        IconAction(R.drawable.ic_history, "Earlier queues", Ink.soft, 19.dp) { model.sheet = Sheet.Queues }
    }
    LazyColumn(state = list, contentPadding = PaddingValues(vertical = 12.dp), modifier = Modifier.fillMaxSize()) {
        itemsIndexed(rows, key = { _, r -> r.first }) { i, (key, id) ->
            val track = model.library.find(id.removePrefix(AudioBus.CLIP)) ?: return@itemsIndexed
            Row(Modifier.then(drag.item(key)).fillMaxWidth().clickable(onClickLabel = "Play") { model.playAt(i) }.padding(start = 26.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Cover(track, Modifier.padding(vertical = 7.dp).size(42.dp), 6.dp)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Label(track.title, Type.row, if (i == now.index) accent else Ink.text)
                    Label(track.artist, Type.small, Ink.soft)
                }
                if (i != now.index && !now.video) IconAction(R.drawable.ic_x, "Remove from queue", Ink.faint, 17.dp) { model.removeFromQueue(i) }
                if (!now.video) Box(Modifier.then(drag.handle(key)).size(48.dp), contentAlignment = Alignment.Center) { Glyph(R.drawable.ic_grip_vertical, Ink.faint, 19.dp) }
            }
        }
    }
    }
}
