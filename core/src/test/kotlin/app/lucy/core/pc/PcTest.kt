package app.lucy.core.pc

import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PcTest {
    @Test fun `codes are read however they are typed`() {
        assertEquals("ABCDE12340", cleanCode(" abcde-l234o "))
        assertNull(cleanCode("ABC"))
        val link = parsePairLink("lucy-pc:1?c=ABCDE12345&i=x1&p=50000&h=192.168.1.5%2C10.0.0.2")!!
        assertEquals(PairLink("ABCDE12345", "x1", listOf("192.168.1.5", "10.0.0.2"), 50000), link)
        assertNull(parsePairLink("https://example.com"))
        assertEquals("192.168.1.5" to PC_PORT, parseAddress(" 192.168.1.5 "))
        assertEquals("192.168.1.5" to 5000, parseAddress("192.168.1.5:5000"))
        assertNull(parseAddress("my pc"))
    }

    /** A phone that keeps everything in memory. */
    private class Phone : PhoneSide {
        val songs = LinkedHashMap<String, PhoneSong>()
        val files = HashMap<String, ByteArray>()
        val playlists = LinkedHashMap<String, PhonePlaylist>()
        val gone = HashSet<String>()
        var breakAt = -1
        override fun library() = PhoneLibrary(songs.values.toList(), playlists.values.toList(), gone.toList())
        override fun cover(name: String) = byteArrayOf(1, 2, 3)
        override fun carryOut(command: PcCommand): PcDone {
            when (command.`do`) {
                "name" -> songs.computeIfPresent(command.song) { _, s -> s.copy(title = command.title, artist = command.artist, album = command.album) }
                "like" -> songs.computeIfPresent(command.song) { _, s -> s.copy(liked = command.on) }
                "remove" -> { songs.remove(command.song); gone += command.song }
                "playlist" -> playlists[command.playlist] = PhonePlaylist(command.playlist, command.name, command.songs.filter { it in songs })
                "dropPlaylist" -> playlists.remove(command.playlist)
            }
            return PcDone(command.id)
        }
        override fun receive(song: PcSong, from: PcClient, left: Int): PcDone {
            if (files.size == breakAt) throw IOException("Wi-Fi went away")
            val out = ByteArrayOutputStream()
            from.song(song, out) {}
            if (song.name.startsWith("broken")) return PcDone(song.id, false, "Damaged")
            files[song.id] = out.toByteArray()
            songs[song.id] = PhoneSong(song.id, song.name, "", song.folder, 1.0, "", false, "c-${song.id}.img", true)
            return PcDone(song.id)
        }
    }

    /** Against the real program for the PC: ./gradlew :core:test -Dpc=/path/to/lucy-pc */
    @Test fun `songs and changes travel from the PC to the phone`() {
        val program = System.getProperty("pc").orEmpty()
        assumeTrue(program.isNotEmpty(), "Lucy for the PC was not built")
        val home = kotlin.io.path.createTempDirectory("lucy").toFile()
        val music = File(home, "Music/Album").apply { mkdirs() }
        fun wav(name: String, seconds: Int) = File(music, name).apply {
            val n = seconds * 16000
            val b = java.nio.ByteBuffer.allocate(44 + n).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            b.put("RIFF".toByteArray()).putInt(36 + n).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16).put("data".toByteArray()).putInt(n)
            for (i in 0 until n) b.put((i * 31 % 251).toByte())
            writeBytes(b.array())
        }
        val one = wav("01 One.wav", 40)
        for (i in 2..9) wav("0$i Song.wav", i)
        wav("broken.wav", 12)
        File(music, "01 One.lrc").writeText("[00:01.00]Hello")
        val process = ProcessBuilder(program, "-no-tray", "-quiet", "-port", "47999", "-data", File(home, "data").path).redirectErrorStream(true).redirectOutput(File(home, "log")).apply { environment()["HOME"] = home.path }.start()
        try {
            fun http(path: String, body: String? = null): String {
                val c = URL("http://127.0.0.1:47999$path").openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
                if (body != null) { c.doOutput = true; c.setRequestProperty("X-Lucy", "1"); c.outputStream.use { it.write(body.toByteArray()) } }
                return c.inputStream.use { it.readBytes() }.decodeToString()
            }
            fun until(what: String, test: () -> Boolean) { repeat(100) { if (runCatching(test).getOrDefault(false)) return; Thread.sleep(100) }; error("Never happened: $what. ${http("/api/state")}") }
            until("songs found") { "\"count\":10" in http("/api/state") }

            http("/api/do", """{"do":"pair"}""")
            val link = parsePairLink(Regex("\"link\":\"([^\"]*)").find(http("/api/state"))!!.groupValues[1].replace("\\u0026", "&"))!!.copy(hosts = listOf("127.0.0.1"))
            assertEquals(PairProblem.WRONG_CODE, assertFailsWith<CantPair> { PcPairing.pair(link.copy(code = "0000000000"), "p1", "Pixel") }.problem)
            val pc = PcPairing.pair(link, "p1", "Pixel")
            assertEquals(PairProblem.OLD_CODE, assertFailsWith<CantPair> { PcPairing.pair(link, "p2", "Thief") }.problem)
            assertFailsWith<NotPaired> { PcClient(pc.copy(token = "wrong")).use { it.waitForWork(0) } }
            assertFailsWith<IOException>("another certificate") { PcClient(pc.copy(print = "00".repeat(32))).use { it.waitForWork(0) } }

            // Nothing is sent until someone asks for it, and a song that was not sent can't be fetched.
            val phone = Phone()
            fun go() = PcClient(pc).use { visit(it, phone) }
            val first = go()
            assertEquals(0, first.added)
            val id = app.lucy.core.localTrackId(one.name, one.length())
            assertFailsWith<PcRefused> { PcClient(pc).use { it.song(PcSong(id, "", 1), ByteArrayOutputStream()) {} } }

            // A waiting phone hears of new songs at once.
            var heard = 0L
            val waiting = thread { heard = PcClient(pc).use { it.waitForWork(first.rev) } }
            Thread.sleep(300)
            http("/api/do", """{"do":"auto","phone":"p1","on":true}""")
            waiting.join(3000)
            assertTrue(heard != 0L && heard != first.rev, "heard $heard")

            // The connection breaks half way, and the next visit goes on from there.
            phone.breakAt = 7
            assertFailsWith<IOException> { go() }
            phone.breakAt = -1
            go()
            assertEquals(9, phone.songs.size)
            assertContentEquals(one.readBytes(), phone.files[id])
            assertEquals("Album", phone.songs[id]!!.album)
            assertTrue("\"note\":\"Damaged\"" in http("/api/state"))
            assertEquals("[00:01.00]Hello", PcClient(pc).use { it.lyrics(id) })

            // Changes made on the PC.
            val other = phone.songs.keys.first { it != id }
            http("/api/do", """{"do":"phoneName","phone":"p1","song":"$id","title":"Ek","artist":"A","album":"B"}""")
            http("/api/do", """{"do":"phoneLike","phone":"p1","song":"$id","on":true}""")
            http("/api/do", """{"do":"phonePlaylist","phone":"p1","name":"Mix","songs":["$id","$other"]}""")
            http("/api/do", """{"do":"phoneRemove","phone":"p1","songs":["$other"]}""")
            assertTrue("\"Ek\"" in http("/api/phone/p1"), "the window shows the change before the phone has it")
            go()
            assertEquals("Ek", phone.songs[id]!!.title)
            assertTrue(phone.songs[id]!!.liked)
            assertEquals("Mix", phone.playlists.values.single().name)
            assertNull(phone.songs[other])
            go()
            assertNull(phone.songs[other], "a removed song does not come back by itself")
            assertTrue("\"changes\":0" in http("/api/state"))

            // The PC got another address.
            assertNotNull(PcFinder.reach(pc.copy(port = 1)), "found again by asking the network")
            PcClient(pc).use { it.bye() }
            assertFailsWith<NotPaired> { go() }
        } finally {
            process.destroy()
            process.waitFor()
            home.deleteRecursively()
        }
    }
}
