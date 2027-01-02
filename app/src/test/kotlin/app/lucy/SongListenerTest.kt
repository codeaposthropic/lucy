package app.lucy

import android.app.Application
import android.os.BatteryManager
import app.lucy.core.Mood
import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.core.dsp.VoiceCurve
import app.lucy.core.soundOf
import app.lucy.data.Heard
import app.lucy.data.Importer
import app.lucy.data.JsonStore
import app.lucy.data.Library
import app.lucy.data.LyricsRepo
import app.lucy.data.LyricsSearch
import app.lucy.data.Settings
import app.lucy.data.SongListener
import app.lucy.data.heardMs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class SongListenerTest {
    private val scope = CoroutineScope(Job())
    private val context = RuntimeEnvironment.getApplication()
    @After fun stop() = scope.cancel()

    /** When thirty lines of a made-up song are sung, with pauses nobody could mistake. */
    private val lines = Random(4).let { r -> var t = 10.0; List(30) { t += 3.0 + r.nextDouble() * if (it % 4 == 0) 14 else 2; t } }
    private val length = lines.last() + 20
    private fun lrc(late: Double) = lines.joinToString("\n") { val t = it - late; "[%02d:%05.2f]Tere pyar mein dil ye gaaye".format((t / 60).toInt(), t % 60) }
    private val voice = VoiceCurve.of(ByteArray((length / 0.4).toInt()) { i -> val t = i * 0.4 + 0.49; if (lines.any { t in it..it + 2.1 }) 90 else 20 }.let { it + it })
    private val sound = soundOf(FloatArray(521).also { it[24] = .1f })

    private val library = Library(context, scope)
    private val settings = JsonStore(File(context.filesDir, "s.json"), Settings.serializer(), Settings(), scope)
    private val lyrics = LyricsRepo(library.lyrics, LyricsSearch({ emptyList() }, { emptyList() }, { _, _ -> throw IOException() }))
    private val heard = CopyOnWriteArrayList<String>()

    private fun song(id: String, late: Double) = Track(id, TrackKind.LOCAL, id, "A", duration = length, uri = "content://$id", hasLyrics = true).also { File(library.lyrics, "$id.lrc").writeText(lrc(late)) }
    private fun listener(charging: Boolean) = shadowOf(context.getSystemService(BatteryManager::class.java)).setIsCharging(charging).let {
        SongListener(context, library, lyrics, settings, Importer(context, library, lyrics, scope), scope) { t, _ -> heard += t.id; if (t.id == "bad") throw IOException() else Heard(voice, sound) }
    }
    private fun <T> soon(block: suspend () -> T) = runBlocking { withTimeout(20_000) { block() } }

    @Test fun `goes through the library once, and every song gets its own timing`() {
        library.store.update { it.copy(tracks = listOf(song("late", 6.0), song("bad", 0.0), song("right", 0.0), song("early", -3.0), song("mine", 6.0), song("close", 6.0))) }
        settings.update { it.copy(nudges = mapOf("mine" to 9000, "close" to -5500)) }
        val l = listener(charging = true)
        soon { library.store.state.first { d -> d.tracks.all { it.shiftHeard || it.id == "bad" } }; l.left.first { it == 0 } }
        assertEquals(-6000.0, library.find("late")!!.heardMs.toDouble(), 500.0)
        assertEquals(0, library.find("right")!!.heardMs)
        assertEquals(3000.0, library.find("early")!!.heardMs.toDouble(), 500.0)
        assertEquals(mapOf("mine" to 9000, "close" to -5500), settings.value.nudges, "corrections by hand stay")
        assertEquals(6, heard.size)
        val album = soon { l.albums.first { a -> a.any { it.mood == Mood.ROMANTIC && it.tracks.size == 5 } } }
        assertTrue(album.any { it.mood == Mood.POP })

        // Other lyrics for the same song need no second listening.
        lyrics.import("late", lrc(-3.0))
        l.started("late")
        soon { library.store.state.first { d -> d.tracks.first { it.id == "late" }.lyricShift < 0 } }
        assertEquals(6, heard.size)
    }

    @Test fun `goes on with the app closed, on Wi-Fi or while charging`() {
        val jobs = context.getSystemService(android.app.job.JobScheduler::class.java)
        library.store.update { it.copy(tracks = listOf(song("a", 6.0))) }
        listener(charging = false)
        soon { while (jobs.allPendingJobs.size < 2) kotlinx.coroutines.delay(20) }
        val (charging, wifi) = jobs.allPendingJobs.sortedBy { it.id }
        assertTrue(charging.isRequireCharging && charging.isPersisted)
        @Suppress("DEPRECATION") assertEquals(android.app.job.JobInfo.NETWORK_TYPE_UNMETERED, wifi.networkType)
        assertTrue(wifi.isPersisted && wifi.isRequireBatteryNotLow && !wifi.isRequireCharging)
    }

    @Test fun `a phone on low battery only listens to what plays`() {
        library.store.update { it.copy(tracks = listOf(song("a", 6.0), song("b", 6.0))) }
        val l = listener(charging = false)
        soon { l.left.first { it == 2 } }
        l.started("b")
        soon { library.store.state.first { d -> d.tracks[1].shiftHeard } }
        assertEquals(listOf("b"), heard); assertNull(library.find("a")!!.sound); assertFalse(library.find("a")!!.shiftHeard)
    }
}
