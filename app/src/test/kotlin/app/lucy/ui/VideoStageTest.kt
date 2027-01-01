package app.lucy.ui

import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.compose.ui.platform.ViewRootForTest
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import app.lucy.LucyApp
import app.lucy.MainActivity
import app.lucy.audio.PlaybackService
import app.lucy.core.Track
import app.lucy.core.TrackKind
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The floating YouTube window: where it goes and how big it is. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class VideoStageTest {
    @Test fun `no size is below what YouTube allows, and none leaves the screen`() {
        for (screen in listOf(320, 360, 411, 600, 1200)) for (large in listOf(false, true)) {
            val s = videoSize(screen.dp, large)
            assertTrue(s.width >= 200.dp && s.height >= 200.dp, "$screen $large $s")
            assertTrue(s.width <= (screen - 16).dp, "$screen $large $s")
        }
    }

    @Test fun `the window stays inside, also when there is hardly any room`() {
        fun keep(x: Float, y: Float, bottom: Float = 600f) = keepIn(Offset(x, y), 200f, 240f, 360f, 30f, bottom, 8f)
        assertEquals(Offset(50f, 100f), keep(50f, 100f))
        assertEquals(Offset(8f, 30f), keep(-500f, -500f))
        assertEquals(Offset(152f, 360f), keep(Float.MAX_VALUE, Float.MAX_VALUE))
        assertEquals(Offset(8f, 30f), keep(0f, 400f, bottom = 100f))
    }

    private fun web(v: View): WebView? = v as? WebView ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { web(g.getChildAt(it)) } }

    @Test(timeout = 90_000) fun `dragging moves it, its buttons work and full screen opens and closes`() {
        VideoStage.spot = null
        // Something on the screen is always turning, so frames only come as time passes.
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        // There is no player service here, only something that never answers.
        shadowOf(app).setComponentNameAndServiceForBindService(android.content.ComponentName(app, PlaybackService::class.java), android.os.Binder())
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val model = ViewModelProvider(activity)[LucyModel::class.java]
        val root = activity.window.decorView
        // Nothing is drawn here, and drawing is what makes Compose lay out again, so the test asks for it.
        fun compose(v: View): ViewRootForTest? = v as? ViewRootForTest ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { compose(g.getChildAt(it)) } }
        fun settle() = repeat(12) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60)); compose(root)!!.measureAndLayoutForTest() }
        fun place(): Offset { settle(); val at = IntArray(2); assertNotNull(web(root)).getLocationInWindow(at); return Offset(at[0].toFloat(), at[1].toFloat()) }
        var down = 0L
        fun touch(action: Int, x: Float, y: Float) {
            if (action == MotionEvent.ACTION_DOWN) down = SystemClock.uptimeMillis()
            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            root.dispatchTouchEvent(e); e.recycle()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        }
        fun drag(from: Offset, by: Offset) {
            touch(MotionEvent.ACTION_DOWN, from.x, from.y)
            for (i in 1..20) touch(MotionEvent.ACTION_MOVE, from.x + by.x * i / 20, from.y + by.y * i / 20)
            touch(MotionEvent.ACTION_UP, from.x + by.x, from.y + by.y)
        }
        fun tap(at: Offset) { touch(MotionEvent.ACTION_DOWN, at.x, at.y); touch(MotionEvent.ACTION_UP, at.x, at.y); settle() }

        model.playVideo(Track("itunes:1", TrackKind.REMOTE, "life, i'm over you", "Zevia", duration = 180.0), emptyList())
        settle()
        model.playerOpen = false
        val first = place()
        // By the picture, which is YouTube's page, and by the bar above it. Pixels are half a dp here.
        for (grip in listOf(Offset(100f, 200f), Offset(60f, -40f))) {
            val before = place()
            drag(before + grip, Offset(-120f, -300f))
            val moved = place() - before
            assertTrue(abs(moved.x + 120f) < 30f && abs(moved.y + 300f) < 40f, "$moved")
            drag(place() + grip, Offset(120f, 300f))
        }
        drag(place() + Offset(100f, 200f), Offset(-900f, -3000f))
        val corner = place()
        assertTrue(corner.x < 40f && corner.y < 250f, "$corner")
        drag(corner + Offset(100f, 200f), Offset(900f, 3000f))
        assertTrue((place() - first).getDistance() < 2f)

        // From the right: close, size, open.
        val right = first.x + 400f
        tap(Offset(right - 132f, first.y - 44f))
        assertTrue(model.settings.value.largeVideo)
        assertEquals(688, (web(root)!!.parent as View).width)
        val picture = View(activity)
        var ended = 0
        web(root)!!.webChromeClient!!.onShowCustomView(picture) { ended++ }
        settle()
        assertNotNull(picture.parent)
        activity.onBackPressedDispatcher.onBackPressed()
        settle()
        assertNull(picture.parent); assertEquals(1, ended); assertNotNull(web(root))

        val large = place()
        tap(Offset(large.x + 688f - 220f, large.y - 44f))
        assertTrue(model.playerOpen)
        model.playerOpen = false
        settle()
        val again = place()
        tap(Offset(again.x + 688f - 44f, again.y - 44f))
        assertTrue(!model.now.value.video); assertNull(web(root))
    }
}
