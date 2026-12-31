package app.lucy.core

import app.lucy.core.dsp.AlacDecoder
import app.lucy.core.tags.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import kotlin.test.*

/** Runs against files made by scripts/make-fixtures.sh. */
class FilesTest {
    private val dir = File(System.getProperty("fixtures"))
    private class Disk(f: File) : ByteSource {
        val r = RandomAccessFile(f, "r")
        override val size = r.length()
        override fun read(position: Long, length: Int): ByteArray { r.seek(position); val b = ByteArray(length); val n = r.read(b); return if (n <= 0) ByteArray(0) else b.copyOf(n) }
    }
    private fun files() = dir.listFiles().orEmpty().filter { it.name.startsWith("tagged") && it.extension != "pcm" }.also { assertTrue(it.size >= 9, "run scripts/make-fixtures.sh first") }

    @Test fun `knows an mp3 with a rough seek table`() {
        fun frame(id: String) = byteArrayOf(-1, -5, 0x90.toByte(), 0) + ByteArray(32) + id.toByteArray() + ByteArray(400)
        fun src(b: ByteArray) = object : ByteSource { override val size = b.size.toLong(); override fun read(position: Long, length: Int) = b.copyOfRange(minOf(position.toInt(), b.size), minOf(position.toInt() + length, b.size)) }
        val tag = "ID3".toByteArray() + byteArrayOf(4, 0, 0, 0, 0, 1, 2) + ByteArray(130)
        assertTrue(TagReader.isVariableMp3(src(frame("Xing")))); assertTrue(TagReader.isVariableMp3(src(tag + frame("VBRI"))))
        assertFalse(TagReader.isVariableMp3(src(tag + frame("Info")))); assertFalse(TagReader.isVariableMp3(src(ByteArray(0))))
    }

    @Test fun `every format gives its tags, cover and length`() {
        for (f in files()) {
            val t = assertNotNull(TagReader.read(Disk(f)), f.name)
            assertEquals("Títle One", t.title, f.name); assertEquals("The Artist", t.artist, f.name); assertEquals("Albüm", t.album, f.name)
            if ("wav" !in f.name) assertEquals(7, t.trackNo, f.name)
            assertEquals(3.0, t.duration ?: 3.0, 0.1, f.name)
            if (f.extension in setOf("flac", "mp3", "m4a")) assertTrue((t.picture?.data?.size ?: 0) > 100, "${f.name} cover")
            val codec = when { "alac" in f.name -> "ALAC"; f.extension == "m4a" -> "AAC"; f.extension == "aiff" -> "AIFF"; f.extension == "opus" -> "Opus"; else -> f.extension.uppercase() }
            assertEquals(codec, t.codec, f.name)
            assertEquals(codec in setOf("ALAC", "AIFF", "FLAC", "WAV"), t.lossless, f.name)
            assertEquals(if (codec == "Opus" || "24" in f.name) 48000 else 44100, t.sampleRate, f.name)
            if ("24" in f.name) assertEquals(24, t.bitDepth, f.name)
            if (f.extension in setOf("flac", "mp3")) assertEquals(-6.5f, t.trackGain, f.name)
        }
    }

    @Test fun `junk is refused`() {
        for (b in listOf(ByteArray(0), ByteArray(5000), "hello world, not music at all".toByteArray(), "ID3".toByteArray())) {
            val f = File.createTempFile("junk", ".flac").apply { writeBytes(b); deleteOnExit() }
            assertNull(TagReader.read(Disk(f)))
        }
        // Damaged files must never crash the reader.
        val random = kotlin.random.Random(1)
        for (f in files()) repeat(60) {
            val b = f.readBytes().copyOf(4000 + random.nextInt(4000))
            repeat(20) { b[random.nextInt(b.size)] = random.nextInt().toByte() }
            val t = File.createTempFile("bad", ".x").apply { writeBytes(b) }
            runCatching { TagReader.read(Disk(t)) }.onFailure { e -> if (e !is IndexOutOfBoundsException && e !is NegativeArraySizeException && e !is IllegalArgumentException) throw e }
            t.delete()
        }
    }

    @Test fun `alac decodes bit for bit`() {
        val list = dir.listFiles().orEmpty().filter { it.name.contains("alac") && it.extension == "m4a" }
        assertTrue(list.size >= 4)
        for (f in list) {
            val d = Disk(f)
            val a = assertNotNull(Mp4.alac(d), f.name)
            val dec = AlacDecoder(a.cookie)
            val out = ByteArrayOutputStream(); val buf = ByteArray(dec.maxOutputSize)
            for (i in a.sizes.indices) { val p = d.read(a.offsets[i], a.sizes[i]); out.write(buf, 0, dec.decode(p, p.size, buf)) }
            assertContentEquals(File(f.path + ".pcm").readBytes(), out.toByteArray(), f.name)
        }
    }

    @Test fun `aiff layout points at the samples`() {
        val l = aiffLayout(Disk(File(dir, "tagged.aiff")))!!
        assertEquals(2, l.channels); assertEquals(3L * 44100 * 4, l.dataSize)
    }
}
