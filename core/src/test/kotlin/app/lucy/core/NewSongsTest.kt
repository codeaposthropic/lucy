package app.lucy.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NewSongsTest {
    private val now = 1_000_000_000L
    private fun track(id: String, uri: String, added: Long) = Track(id, TrackKind.LOCAL, id, "x", uri = uri, addedAt = added)
    private fun media(id: String, added: Long, path: String = "/storage/emulated/0/Music/$id.mp3", modified: Long = 5) = PhoneFile(id, "content://media/external/audio/media/$id", path, modified, added)
    private fun inFolder(id: String, modified: Long = 5) = PhoneFile(id, "content://tree/$id", "/$id.mp3", modified, folder = "T")
    private fun List<PhoneFile>.ids() = map { it.id }

    @Test fun `the first look adds what came after the last import and nothing older`() {
        val r = newFiles(listOf(media("a", 100), media("gone", 100), media("new", 900)), listOf(track("a", "content://media/external/audio/media/a", 500)), emptySet(), Watch(), now)
        assertEquals(listOf("new"), r.add.ids())
        assertEquals(500, r.watch.since)
    }

    @Test fun `removed and refused songs stay out`() {
        val r = newFiles(listOf(media("r", 900), media("s", 900), media("n", 900)), emptyList(), setOf("r"), Watch(500, seen = setOf("s")), now)
        assertEquals(listOf("n"), r.add.ids())
    }

    @Test fun `an empty library starts from now`() {
        val r = newFiles(listOf(media("a", 100)), emptyList(), emptySet(), Watch(), now)
        assertTrue(r.add.isEmpty())
        assertEquals(now, r.watch.since)
    }

    @Test fun `a folder is learned first and gives new songs after that, whatever their date`() {
        val first = newFiles(listOf(inFolder("old")), listOf(track("a", "content://tree/a", 500)), emptySet(), Watch(), now)
        assertTrue(first.add.isEmpty())
        val second = newFiles(listOf(inFolder("old"), inFolder("copied")), emptyList(), emptySet(), first.watch, now)
        assertEquals(listOf("copied"), second.add.ids())
    }

    @Test fun `a song that Android knows is new is not learned away by its folder`() {
        val r = newFiles(listOf(inFolder("n"), media("n", 900)), listOf(track("a", "content://tree/a", 500)), emptySet(), Watch(), now)
        assertEquals(listOf("n"), r.add.ids())
        assertFalse("n" in r.watch.seen)
    }

    @Test fun `an edited file is not a new song`() {
        assertTrue(newFiles(listOf(media("b", 900).copy(uri = "content://media/1")), listOf(track("a", "content://media/1", 500)), emptySet(), Watch(500), now).add.isEmpty())
    }

    @Test fun `a file that is still being copied waits`() {
        val r = newFiles(listOf(media("n", 900, modified = now - 1000)), emptyList(), emptySet(), Watch(500), now)
        assertTrue(r.add.isEmpty() && r.unfinished)
        assertEquals(listOf("n"), newFiles(listOf(media("n", 900, modified = now - 1000)), emptyList(), emptySet(), r.watch, now + SETTLE_MS).add.ids())
    }

    @Test fun `tones and spoken notes are not music`() {
        for (p in listOf(
            "/storage/emulated/0/Ringtones/a.mp3", "/storage/emulated/0/Recordings/Voice Recorder/Voice 001.m4a", "/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes/202653/x.opus",
            "/Music/PTT-20261231-WA0001.opus", "/Download/AUD-20261231-WA0003.m4a", "/Music/Recording_20261231.m4a", "/MIUI/sound_recorder/call.mp3", "/Download/Voice 004.m4a",
        )) assertTrue(notMusic(p), p)
        for (p in listOf(
            "/storage/emulated/0/Music/Banjaare - Barsaat.mp3", "/storage/emulated/0/Download/back to friends.mp3", "/Download/AUD-20261231-WA0003.mp3", "/Music/Call Me Maybe.mp3",
            "/Music/Voices.mp3", "/Music/Recovery.mp3", "/Music/Calling You.m4a", "/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Audio/song.mp3", "/Music/7 Rings.mp3", "/Music/Audio.mp3",
        )) assertFalse(notMusic(p), p)
    }
}
