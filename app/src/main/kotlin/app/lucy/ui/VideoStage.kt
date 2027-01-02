package app.lucy.ui

import android.content.pm.ActivityInfo
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.lucy.R
import kotlin.math.roundToInt

object VideoStage {
    /** Where the open player wants the video, in root pixels. Null lets it float. */
    var slot by mutableStateOf<Rect?>(null)
    /** The corner the floating window was dragged to, in pixels. Null is its first place, above the mini player. */
    var spot by mutableStateOf<Offset?>(null)
}

private val BAR = 44.dp
private val EDGE = 8.dp
/** YouTube does not allow its player to be smaller than this, in either direction. */
private val LEAST = 200.dp

/** The picture's size in the floating window. */
internal fun videoSize(screen: Dp, large: Boolean): DpSize {
    if (!large) return DpSize(LEAST, LEAST)
    val width = (screen - EDGE * 2).coerceAtMost(480.dp).coerceAtLeast(LEAST)
    return DpSize(width, (width * 9 / 16).coerceAtLeast(LEAST))
}

/** Keeps a window of [width] x [height] inside the space from [top] to [bottom], [edge] away from the sides. */
internal fun keepIn(at: Offset, width: Float, height: Float, right: Float, top: Float, bottom: Float, edge: Float) =
    Offset(at.x.coerceIn(edge, maxOf(edge, right - edge - width)), at.y.coerceIn(top, maxOf(top, bottom - height)))

/**
 * One video surface for the whole app. It moves; it is never rebuilt. With the player closed it stays
 * on screen as a small window, which can be dragged anywhere and has two sizes, until it is closed.
 */
@Composable
fun FloatingVideo(top: Dp, bottom: Dp) {
    val model = LocalModel.current
    val now by model.now.collectAsState()
    if (!now.video) return
    val settings by model.settings.collectAsState()
    val slot = VideoStage.slot
    val density = LocalDensity.current
    val generation by model.video.generation.collectAsState()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val large = settings.largeVideo
        val picture = videoSize(maxWidth, large)
        fun inside(at: Offset) = with(density) {
            keepIn(at, picture.width.toPx(), (picture.height + BAR).toPx(), maxWidth.toPx(), (top + EDGE).toPx(), (maxHeight - bottom).toPx(), EDGE.toPx())
        }
        // The first place is the bottom right. Keeping it inside puts it there.
        fun spot() = inside(VideoStage.spot ?: Offset(Float.MAX_VALUE, Float.MAX_VALUE))
        val drag by rememberUpdatedState { by: Offset -> VideoStage.spot = inside(spot() + by) }
        val place = if (slot != null) with(density) {
            Modifier.offset { IntOffset(slot.left.roundToInt(), slot.top.roundToInt()) }.size(slot.width.toDp(), slot.height.toDp())
        } else Modifier.offset { spot().let { IntOffset(it.x.roundToInt(), it.y.roundToInt()) } }.size(picture.width, picture.height + BAR).clip(RoundedCornerShape(12.dp)).dragged { drag(it) }.testTag("video window")
        Column(place.background(Ink.raised)) {
            if (slot == null) Row(Modifier.fillMaxWidth().height(BAR).padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Glyph(R.drawable.ic_grip_vertical, Ink.faint, 18.dp)
                Box(Modifier.weight(1f).padding(start = 6.dp)) { if (large) Label(now.track?.title.orEmpty(), Type.small, Ink.soft) }
                IconAction(R.drawable.ic_chevron_up, "Open the player", Ink.soft, 20.dp, modifier = Modifier.size(BAR)) { model.playerOpen = true }
                IconAction(if (large) R.drawable.ic_minimize_2 else R.drawable.ic_maximize_2, if (large) "Smaller video" else "Larger video", Ink.soft, 16.dp, modifier = Modifier.size(BAR)) { model.app.settings.update { it.copy(largeVideo = !large) } }
                IconAction(R.drawable.ic_x, "Close video", Ink.soft, 17.dp, modifier = Modifier.size(BAR)) { model.stopVideo() }
            }
            key(generation) { AndroidView({ model.video.view() }, if (slot == null) Modifier.fillMaxWidth().height(picture.height) else Modifier.fillMaxSize()) }
        }
    }
}

/**
 * Dragging anywhere on the window moves it. YouTube's page would swallow every touch, so this looks at them first and
 * takes over once the finger really moves. Taps still reach YouTube, and so does its own time bar along the bottom.
 */
private fun Modifier.dragged(by: (Offset) -> Unit): Modifier {
    var origin = Offset.Zero
    return onGloballyPositioned { origin = it.positionInRoot() }.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (down.position.y > size.height - 40.dp.toPx()) return@awaitEachGesture
            // The window moves under the finger, so distances are measured on the screen and not in the window.
            var last = origin + down.position
            val start = last
            var moving = false
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                val here = origin + change.position
                if (!moving && (here - start).getDistance() > viewConfiguration.touchSlop) { moving = true; last = here }
                if (moving) {
                    if (here != last) by(here - last)
                    last = here
                    change.consume()
                }
                if (!change.pressed) break
            }
        }
    }
}

/** The video over the whole screen, sideways. YouTube's own button in the corner of the picture starts and ends it. */
@Composable
fun FullScreenVideo() {
    val model = LocalModel.current
    val view: View = model.video.full.collectAsState().value ?: return
    val activity = LocalActivity.current
    DisposableEffect(activity) {
        val window = activity?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.hide(WindowInsetsCompat.Type.systemBars())
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        onDispose {
            bars?.show(WindowInsetsCompat.Type.systemBars())
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    BackHandler { model.video.leaveFull() }
    key(view) {
        AndroidView({ view.also { (it.parent as? ViewGroup)?.removeView(it) } }, Modifier.fillMaxSize().background(Color.Black))
    }
}
