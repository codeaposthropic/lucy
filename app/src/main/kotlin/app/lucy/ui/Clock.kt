package app.lucy.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.lucy.core.Track
import app.lucy.core.formatTime
import kotlinx.coroutines.delay

/** Reads the real playback position every 60 ms, only while this is on screen. */
@Composable
fun rememberPosition(): State<Double> {
    val model = LocalModel.current
    val owner = LocalLifecycleOwner.current
    return produceState(model.position(), model, owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) { value = model.position(); delay(60) } }
    }
}

/** Waveform scrubber. Until a song has been analysed, and for streams, it is a plain line. */
@Composable
fun Scrubber(track: Track, modifier: Modifier = Modifier) {
    val model = LocalModel.current
    val position by rememberPosition()
    val demo by model.app.analyzer.demoPeaks.collectAsState()
    val peaks = remember(track.id, track.peaks, demo) { (track.peaks ?: demo[track.id])?.chunked(2)?.map { it.toInt(16) / 255f } }
    val now by model.now.collectAsState()
    val bars = if (now.clip || now.video) null else peaks?.takeIf { it.size >= 20 }
    var drag by remember { mutableFloatStateOf(-1f) }
    val duration = model.duration()
    val fraction = if (drag >= 0) drag else if (duration > 0) (position / duration).toFloat().coerceIn(0f, 1f) else 0f
    val color = accent
    val length by rememberUpdatedState(duration)
    Column(modifier) {
        Canvas(
            Modifier.fillMaxWidth().height(52.dp)
                .semantics {
                    contentDescription = "Position, ${formatTime(position)} of ${formatTime(duration)}"
                    progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                    setProgress { model.seek(it.toDouble() * length); true }
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        drag = (down.position.x / size.width).coerceIn(0f, 1f)
                        horizontalDrag(down.id) { it.consume(); drag = (it.position.x / size.width).coerceIn(0f, 1f) }
                        model.seek(drag.toDouble() * length)
                        drag = -1f
                    }
                },
        ) {
            if (bars == null) {
                val y = size.height / 2
                drawLine(Ink.line, Offset(0f, y), Offset(size.width, y), 3.dp.toPx(), androidx.compose.ui.graphics.StrokeCap.Round)
                drawLine(color, Offset(0f, y), Offset(size.width * fraction, y), 3.dp.toPx(), androidx.compose.ui.graphics.StrokeCap.Round)
                drawCircle(color, 6.dp.toPx(), Offset(size.width * fraction, y))
            } else {
                val count = (size.width / 4.dp.toPx()).toInt().coerceIn(20, bars.size)
                val step = size.width / count
                val width = step * 0.56f
                for (i in 0 until count) {
                    val a = i * bars.size / count
                    val b = ((i + 1) * bars.size / count).coerceAtLeast(a + 1)
                    val h = (bars.subList(a, b).max() * size.height).coerceAtLeast(2.dp.toPx())
                    val played = (i + 0.5f) / count <= fraction
                    drawRoundRect(if (played) color else Ink.faint.copy(alpha = 0.45f), Offset(i * step, (size.height - h) / 2), Size(width, h), CornerRadius(width / 2))
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Label(formatTime(if (drag >= 0) drag * duration else position), Type.mono, Ink.soft)
            Label(formatTime(duration), Type.mono, Ink.faint)
        }
    }
}
