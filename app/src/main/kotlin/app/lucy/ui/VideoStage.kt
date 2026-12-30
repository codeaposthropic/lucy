package app.lucy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.lucy.R
import kotlin.math.roundToInt

object VideoStage {
    /** Where the open player wants the video, in root pixels. Null docks it above the mini player. */
    var slot by mutableStateOf<Rect?>(null)
}

/**
 * One video surface for the whole app. It moves; it is never rebuilt. With the player closed it stays
 * on screen as a small window (never below YouTube's 200 x 200 minimum) until it is closed.
 */
@Composable
fun FloatingVideo(bottom: androidx.compose.ui.unit.Dp) {
    val model = LocalModel.current
    val now by model.now.collectAsState()
    if (!now.video) return
    val slot = VideoStage.slot
    val density = LocalDensity.current
    val generation by model.video.generation.collectAsState()
    Box(Modifier.fillMaxSize()) {
        val place = if (slot != null) with(density) {
            Modifier.offset { IntOffset(slot.left.roundToInt(), slot.top.roundToInt()) }.size(slot.width.toDp(), slot.height.toDp())
        } else Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = bottom).width(260.dp).clip(RoundedCornerShape(12.dp))
        Column(place.background(Ink.raised)) {
            if (slot == null) Row(Modifier.fillMaxWidth().height(44.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Label(now.track?.title.orEmpty(), Type.small, Ink.soft, Modifier.weight(1f))
                IconAction(R.drawable.ic_x, "Close video", Ink.soft, 17.dp) { model.stopVideo() }
            }
            key(generation) { AndroidView({ model.video.view() }, if (slot == null) Modifier.fillMaxWidth().height(200.dp) else Modifier.fillMaxSize()) }
        }
    }
}
