package app.lucy

import android.app.Application
import app.lucy.core.Heard
import app.lucy.core.Listening
import app.lucy.core.SongTag
import app.lucy.core.SpotifyTaste
import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.data.Backup
import app.lucy.data.Importer
import app.lucy.data.JsonStore
import app.lucy.data.Library
import app.lucy.data.Look
import app.lucy.data.LyricsRepo
import app.lucy.data.LyricsSearch
import app.lucy.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Writes a real backup file and brings it back on an empty phone. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class BackupFileTest {
    private val scope = CoroutineScope(Job())
    @After fun stop() = scope.cancel()

    private inner class Phone(name: String) {
        private val base = RuntimeEnvironment.getApplication()
        private val home = File(base.cacheDir, name).apply { mkdirs() }
        private val context = object : android.content.ContextWrapper(base) { override fun getFilesDir() = home; override fun getCacheDir() = File(home, "cache").apply { mkdirs() } }
        val library = Library(context, scope)
        val settings = JsonStore(File(home, "settings.json"), Settings.serializer(), Settings(), scope)
        val listening = JsonStore(File(home, "listening.json"), Listening.serializer(), Listening(), scope)
        private val spotify = JsonStore(File(home, "spotify.json"), SpotifyTaste.serializer(), SpotifyTaste(), scope)
        private val lyrics = LyricsRepo(library.lyrics, LyricsSearch({ emptyList() }, { emptyList() }, { _, _ -> throw IOException() }))
        val backup = Backup(context, library, settings, listening, spotify, Importer(context, library, lyrics, scope))
        fun saved() = ByteArrayOutputStream().also(backup::write).toByteArray()
    }

    private fun filled() = Phone("old").apply {
        val song = Track("l1", TrackKind.LOCAL, "Parelima", "Sushant KC", duration = 200.0, uri = "content://old/1", coverFile = "c.img", hasLyrics = true)
        library.store.update { it.copy(tracks = listOf(song)) }
        library.createPlaylist("Road", listOf("l1"))
        File(library.covers, "c.img").writeBytes(byteArrayOf(1, 2, 3))
        File(library.lyrics, "l1.lrc").writeText("[00:01.00]परेलीमा")
        settings.update { it.copy(youtubeKey = "secret-key", look = Look.LIGHT, speed = 1.25f) }
        listening.update { Listening(mapOf("2026-12" to mapOf("l1" to Heard(7, 900))), mapOf("2026-12-31" to 900), mapOf("l1" to SongTag("Parelima", "Sushant KC", 5))) }
    }

    @Test fun `everything arrives on the new phone`() {
        val file = filled().saved()
        val new = Phone("new")
        new.settings.update { it.copy(youtubeKey = "my own") }
        val r = new.backup.read(file.inputStream())
        assertEquals(listOf(1, 1, 1), listOf(r.songs, r.playlists, r.missing))
        assertEquals("Parelima", new.library.find("l1")!!.title)
        assertNull(new.library.find("l1")!!.uri)
        assertEquals("Road", new.library.store.value.playlists.single().name)
        assertEquals(3, File(new.library.covers, "c.img").length())
        assertTrue("परेलीमा" in File(new.library.lyrics, "l1.lrc").readText())
        assertEquals(Look.LIGHT, new.settings.value.look)
        assertEquals("my own", new.settings.value.youtubeKey)
        assertEquals(7, new.listening.value.counts()["l1"]!!.plays)
        new.backup.read(file.inputStream())
        assertEquals(7, new.listening.value.counts()["l1"]!!.plays, "restoring twice doubles nothing")
    }

    @Test fun `the YouTube key is not in the file`() {
        val zip = java.util.zip.ZipInputStream(filled().saved().inputStream())
        generateSequence { zip.nextEntry }.forEach { e -> assertFalse("secret-key" in zip.readBytes().decodeToString(), e.name) }
    }

    @Test fun `other files change nothing`() {
        val new = filled()
        val before = new.library.store.value
        assertFailsWith<IOException> { new.backup.read("not a zip".byteInputStream()) }
        val evil = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z -> z.putNextEntry(ZipEntry("covers/../../x")); z.write(1); z.closeEntry(); z.putNextEntry(ZipEntry("library.json")); z.write("{}".toByteArray()); z.closeEntry() } }
        assertFailsWith<IOException> { new.backup.read(evil.toByteArray().inputStream()) }
        assertFailsWith<IOException> { new.backup.read(filled().saved().let { it.copyOf(it.size / 2) }.inputStream()) }
        assertEquals(before.tracks, new.library.store.value.tracks)
    }
}
