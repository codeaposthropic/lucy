package app.lucy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.lucy.core.LetteredSongs
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.roundToInt

val LetterBarWidth = 24.dp

/** Letters down the side of a song list. Tap one, or slide along them, to jump. The songs must be the last items of [list]. */
@Composable
fun LetterBar(songs: LetteredSongs, list: LazyListState, modifier: Modifier = Modifier) {
    val current by rememberUpdatedState(songs)
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    /** The letter under the finger, as an index into the stops, and the finger's height on the bar. */
    var held by remember { mutableStateOf<Int?>(null) }
    var y by remember { mutableStateOf(0f) }

    fun first() = (list.layoutInfo.totalItemsCount - current.tracks.size).coerceAtLeast(0)
    fun jump(stop: Int) { scope.launch { list.scrollToItem(first() + current.stops[stop].at) } }
    val seen by remember { derivedStateOf { current.stopAt((list.firstVisibleItemIndex - first()).coerceAtLeast(0)) } }
    val lit = (held ?: seen).coerceAtMost(songs.stops.lastIndex)

    BoxWithConstraints(
        modifier.width(LetterBarWidth).fillMaxHeight().systemGestureExclusion()
            .clearAndSetSemantics {
                contentDescription = "Jump to a letter"
                stateDescription = songs.stops[lit].label
                progressBarRangeInfo = ProgressBarRangeInfo(lit.toFloat(), 0f..songs.stops.lastIndex.toFloat(), (songs.stops.size - 2).coerceAtLeast(0))
                setProgress { jump(it.roundToInt().coerceIn(songs.stops.indices)); true }
            }
            .pointerInput(Unit) {
                fun touch(at: Float) {
                    val s = current
                    y = at.coerceIn(0f, size.height.toFloat())
                    val under = (y / size.height * s.stops.size).toInt().coerceIn(s.stops.indices)
                    // An unused letter has nothing to show, so light up the one the list goes to.
                    val stop = s.stopAt(s.stops[under].at)
                    if (stop == held) return
                    held = stop
                    haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
                    jump(stop)
                }
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    try {
                        touch(down.position.y)
                        verticalDrag(down.id) { it.consume(); touch(it.position.y) }
                    } finally { held = null }
                }
            },
    ) {
        // On a short screen only every second or third letter is written, but all of them still work.
        val step = ceil(11.dp * songs.stops.size / maxHeight).toInt().coerceAtLeast(1)
        val size = with(LocalDensity.current) { 10.dp.toSp() }
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            songs.stops.forEachIndexed { i, s ->
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (i % step == 0) Label(s.label, Type.small.copy(fontSize = size, lineHeight = size * 1.3f), if (i == lit) accent else if (s.used) Ink.soft else Ink.faint.copy(alpha = 0.55f), Modifier.wrapContentHeight(unbounded = true))
                }
            }
        }
        held?.let {
            val a = LocalAccent.current
            val half = with(LocalDensity.current) { 32.dp.roundToPx() }
            Box(
                Modifier.offset { IntOffset(-half * 2 - half / 2, y.roundToInt() - half) }.requiredSize(64.dp).background(a.color, CircleShape),
                contentAlignment = Alignment.Center,
            ) { Label(songs.stops[lit].label, Type.hero, a.ink) }
        }
    }
}
