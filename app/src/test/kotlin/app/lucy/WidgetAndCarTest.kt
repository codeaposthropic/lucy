package app.lucy

import android.appwidget.AppWidgetManager
import android.widget.TextView
import app.lucy.audio.BrowseTree
import app.lucy.audio.LucyWidget
import app.lucy.core.SmartPlaylist
import app.lucy.core.Track
import app.lucy.core.TrackKind
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The parts of Lucy that other apps show: the home screen and the car. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetAndCarTest {
    private val app get() = RuntimeEnvironment.getApplication() as LucyApp
    private fun song(i: Int) = Track("l$i", TrackKind.LOCAL, "Song $i", if (i % 2 == 0) "Sushant KC" else "Banjaare", album = "Album ${i % 3}", duration = 200.0, uri = "content://x/$i", liked = i == 1, addedAt = i.toLong())

    @Before fun fill() {
        app.library.store.update { it.copy(tracks = List(14, ::song) + song(99).copy(uri = null)) }
        app.library.createPlaylist("Road", listOf("l3", "l1", "l99"))
        app.library.saveSmart(SmartPlaylist("s", "Loved", liked = true))
    }

    @Test fun `every folder in the car leads to songs that can be played`() {
        val tree = BrowseTree(app)
        var songs = 0
        fun walk(id: String, depth: Int) {
            for (m in assertNotNull(tree.children(id), id)) {
                if (m.mediaMetadata.isBrowsable == true) { assertTrue(depth < 3); walk(m.mediaId, depth + 1) } else {
                    songs++
                    assertEquals(true, m.mediaMetadata.isPlayable)
                    val (list, at) = assertNotNull(tree.queue(m.mediaId), m.mediaId)
                    assertEquals(m.mediaMetadata.title.toString(), list[at].title)
                    assertTrue(list.none { it.uri == null }, "a missing file must not be offered")
                }
            }
        }
        walk(BrowseTree.ROOT, 0)
        assertTrue(songs > 50, "$songs")
        assertEquals("Road", tree.children("lists")!![0].mediaMetadata.title.toString())
        assertEquals(listOf("Song 3", "Song 1"), tree.songs("list:" + app.library.store.value.playlists[0].id)!!.map { it.title })
        assertEquals(7, tree.search("sushant").size)
        assertNull(tree.children("nonsense"))
        assertNull(tree.queue("nonsense"))
    }

    @Test fun `the widget shows the song and its buttons`() = runBlocking {
        val manager = AppWidgetManager.getInstance(app)
        val id = shadowOf(manager).createWidget(LucyWidget::class.java, R.layout.widget)
        app.widget.show(app.library.find("l2"), true)
        app.widget.draw()
        val view = shadowOf(manager).getViewFor(id)
        assertEquals("Song 2", view.findViewById<TextView>(R.id.title).text.toString())
        assertEquals("Sushant KC", view.findViewById<TextView>(R.id.artist).text.toString())
        assertEquals("Pause", view.findViewById<android.view.View>(R.id.play).contentDescription)
        assertTrue(listOf(R.id.play, R.id.next, R.id.back, R.id.widget).all { view.findViewById<android.view.View>(it).hasOnClickListeners() })
        Unit
    }
}
