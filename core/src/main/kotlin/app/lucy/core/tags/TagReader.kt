package app.lucy.core.tags

import app.lucy.core.ReplayGain
import java.nio.charset.Charset

/** Random access to a file, whatever it is stored in. */
interface ByteSource {
    val size: Long
    /** Reads up to [length] bytes; the result is shorter at the end of the file. */
    fun read(position: Long, length: Int): ByteArray
}

class Picture(val mime: String, val data: ByteArray)

class Tags {
    var title: String? = null
    var artist: String? = null
    var album: String? = null
    var albumArtist: String? = null
    var genre: String? = null
    var trackNo: Int? = null
    var discNo: Int? = null
    var year: Int? = null
    var codec = ""
    var lossless = false
    var sampleRate: Int? = null
    var bitDepth: Int? = null
    var channels: Int? = null
    var duration: Double? = null
    var trackGain: Float? = null
    var albumGain: Float? = null
    var trackPeak: Float? = null
    var lyrics: String? = null
    var picture: Picture? = null
    private var pictureRank = -1

    val replayGain get() = if (trackGain == null && albumGain == null) null else ReplayGain(trackGain, albumGain, trackPeak)

    /** Front cover (type 3) wins over any other picture. */
    fun offer(type: Int, mime: String, data: ByteArray) {
        val rank = if (type == 3) 2 else if (type == 0) 1 else 0
        if (data.size > 32 && rank > pictureRank) { picture = Picture(mime, data); pictureRank = rank }
    }

    /** Vorbis comment names; ID3 TXXX and iTunes freeform atoms use the same ones. */
    fun comment(key: String, raw: String) {
        val value = raw.trim('\u0000', ' ', '\n', '\r')
        if (value.isEmpty()) return
        when (key.uppercase()) {
            "TITLE" -> title = title ?: value
            "ARTIST" -> artist = artist?.let { "$it, $value" } ?: value
            "ALBUM" -> album = album ?: value
            "ALBUMARTIST", "ALBUM ARTIST", "ALBUM_ARTIST" -> albumArtist = albumArtist ?: value
            "GENRE" -> genre = genre ?: value
            "TRACKNUMBER", "TRACK" -> trackNo = trackNo ?: leadingInt(value)
            "DISCNUMBER", "DISC" -> discNo = discNo ?: leadingInt(value)
            "DATE", "YEAR", "ORIGINALDATE" -> year = year ?: Regex("\\d{4}").find(value)?.value?.toInt()
            "REPLAYGAIN_TRACK_GAIN" -> trackGain = decibels(value)
            "REPLAYGAIN_ALBUM_GAIN" -> albumGain = decibels(value)
            "REPLAYGAIN_TRACK_PEAK" -> trackPeak = value.toFloatOrNull()
            // Opus gains are Q7.8 against -23 LUFS; ReplayGain 2 uses -18.
            "R128_TRACK_GAIN" -> trackGain = trackGain ?: value.toIntOrNull()?.let { it / 256f + 5 }
            "R128_ALBUM_GAIN" -> albumGain = albumGain ?: value.toIntOrNull()?.let { it / 256f + 5 }
            "SYNCEDLYRICS" -> lyrics = value
            "LYRICS", "UNSYNCEDLYRICS", "UNSYNCED LYRICS" -> lyrics = lyrics ?: value
        }
    }

    private fun decibels(s: String) = Regex("[-+]?\\d+(\\.\\d+)?").find(s)?.value?.toFloatOrNull()
    private fun leadingInt(s: String) = s.takeWhile { it.isDigit() }.toIntOrNull()?.takeIf { it > 0 }
}

/** Reads tags, artwork and stream facts by looking at the content, never at the file extension. */
/** Where the frames of an MP3 are, and the microsecond each of them starts at. */
class Mp3Index(private val positions: LongArray, private val times: LongArray, val durationUs: Long) {
    private fun floor(a: LongArray, v: Long) = a.binarySearch(v).let { if (it >= 0) it else -it - 2 }.coerceAtLeast(0)
    /** The last known frame at or before [timeUs]: its time and its position. */
    fun before(timeUs: Long): Pair<Long, Long> = floor(times, timeUs).let { times[it] to positions[it] }
    fun timeAt(position: Long): Long = times[floor(positions, position)]
}

object TagReader {
    /** Null when this is not an MP3. */
    fun indexMp3(src: ByteSource): Mp3Index? = Id3.index(src)

    /** Null when the bytes are not a known audio container. */
    fun read(src: ByteSource): Tags? {
        val head = src.read(0, 64)
        if (head.size < 12) return null
        val tags = Tags()
        var start = 0L
        if (head.ascii(0, 3) == "ID3") start = Id3.read(src, 0, tags)
        val h = if (start == 0L) head else src.read(start, 64)
        if (h.size < 4) return null
        when {
            h.ascii(0, 4) == "fLaC" -> Flac.read(src, start, tags)
            h.ascii(0, 4) == "OggS" -> Ogg.read(src, tags)
            h.ascii(4, 4) == "ftyp" -> Mp4.read(src, tags)
            h.ascii(0, 4) == "RIFF" && h.ascii(8, 4) == "WAVE" -> Riff.wav(src, tags)
            h.ascii(0, 4) == "FORM" && h.ascii(8, 4).startsWith("AIF") -> Riff.aiff(src, tags)
            start > 0 || isMpegSync(h) -> {
                val adts = h.size > 1 && h.u8(0) == 0xFF && h.u8(1) and 0xF6 == 0xF0
                tags.codec = if (adts) "AAC" else "MP3"
                if (!adts) Id3.mpeg(src, start, tags)
            }
            else -> return null
        }
        return tags
    }

    private fun isMpegSync(h: ByteArray) = h.size > 1 && h.u8(0) == 0xFF && h.u8(1) and 0xE0 == 0xE0
}

internal fun ByteArray.u8(i: Int) = this[i].toInt() and 255
internal fun ByteArray.be16(i: Int) = u8(i) shl 8 or u8(i + 1)
internal fun ByteArray.be24(i: Int) = u8(i) shl 16 or (u8(i + 1) shl 8) or u8(i + 2)
internal fun ByteArray.be32(i: Int) = u8(i) shl 24 or be24(i + 1)
internal fun ByteArray.be64(i: Int) = (be32(i).toLong() shl 32) or (be32(i + 4).toLong() and 0xFFFFFFFFL)
internal fun ByteArray.le16(i: Int) = u8(i) or (u8(i + 1) shl 8)
internal fun ByteArray.le32(i: Int) = le16(i) or (le16(i + 2) shl 16)
internal fun ByteArray.ascii(i: Int, n: Int) = if (i + n > size) "" else String(this, i, n, Charsets.ISO_8859_1)

internal const val MAX_BLOCK = 24 * 1024 * 1024

internal object Flac {
    fun read(src: ByteSource, start: Long, tags: Tags) {
        tags.codec = "FLAC"
        tags.lossless = true
        var at = start + 4
        while (true) {
            val h = src.read(at, 4)
            if (h.size < 4) return
            val length = h.be24(1)
            when (h.u8(0) and 127) {
                0 -> src.read(at + 4, 34).let { if (it.size == 34) streamInfo(it, tags) }
                4 -> comments(src.read(at + 4, length), tags)
                6 -> picture(src.read(at + 4, length), tags)
            }
            at += 4 + length
            if (h.u8(0) and 128 != 0) return
        }
    }

    private fun streamInfo(b: ByteArray, tags: Tags) {
        val bits = b.be64(10)
        tags.sampleRate = (bits ushr 44).toInt()
        tags.channels = (bits ushr 41 and 7).toInt() + 1
        tags.bitDepth = (bits ushr 36 and 31).toInt() + 1
        val frames = bits and 0xFFFFFFFFFL
        if (frames > 0 && tags.sampleRate!! > 0) tags.duration = frames.toDouble() / tags.sampleRate!!
    }

    fun comments(b: ByteArray, tags: Tags) {
        var at = 4 + (if (b.size >= 4) b.le32(0) else return)
        if (at < 4 || at + 4 > b.size) return
        val count = b.le32(at)
        at += 4
        repeat(count.coerceIn(0, 10_000)) {
            if (at + 4 > b.size) return
            val n = b.le32(at)
            at += 4
            if (n < 0 || n > b.size - at) return
            val entry = String(b, at, n, Charsets.UTF_8)
            at += n
            val eq = entry.indexOf('=')
            if (eq > 0) {
                if (entry.startsWith("METADATA_BLOCK_PICTURE", true))
                    runCatching { picture(java.util.Base64.getMimeDecoder().decode(entry.substring(eq + 1)), tags) }
                else tags.comment(entry.substring(0, eq), entry.substring(eq + 1))
            }
        }
    }

    fun picture(b: ByteArray, tags: Tags) {
        if (b.size < 32) return
        val type = b.be32(0)
        var at = 4
        val mimeLength = b.be32(at)
        if (mimeLength !in 0..200) return
        val mime = b.ascii(at + 4, mimeLength)
        at += 4 + mimeLength
        if (at + 4 > b.size) return
        val description = b.be32(at)
        if (description < 0 || description > b.size) return
        at += 4 + description + 16
        if (at + 4 > b.size) return
        val n = b.be32(at)
        at += 4
        if (n <= 0 || n > b.size - at) return
        tags.offer(type, mime, b.copyOfRange(at, at + n))
    }
}

internal object Id3 {
    /** Reads an ID3v2 tag at [at] and returns where it ends. */
    fun read(src: ByteSource, at: Long, tags: Tags): Long {
        val h = src.read(at, 10)
        if (h.size < 10 || h.ascii(0, 3) != "ID3") return at
        val version = h.u8(3)
        val flags = h.u8(5)
        val size = synchsafe(h, 6)
        val end = at + 10 + size + if (flags and 0x10 != 0) 10 else 0
        if (size > MAX_BLOCK || version !in 2..4) return end
        var body = src.read(at + 10, size)
        if (flags and 0x80 != 0 && version < 4) body = resync(body)
        var i = 0
        if (flags and 0x40 != 0 && version > 2 && body.size > 4) i = if (version == 4) synchsafe(body, 0) else body.be32(0) + 4
        val header = if (version == 2) 6 else 10
        while (i >= 0 && i + header <= body.size && body[i] != 0.toByte()) {
            val id = body.ascii(i, if (version == 2) 3 else 4)
            val n = when (version) { 2 -> body.be24(i + 3); 3 -> body.be32(i + 4); else -> synchsafe(body, i + 4) }
            val frameFlags = if (version == 2) 0 else body.u8(i + 9)
            i += header
            if (n <= 0 || n > body.size - i) break
            var data = body.copyOfRange(i, i + n)
            i += n
            if (version == 4) {
                if (frameFlags and 1 != 0 && data.size > 4) data = data.copyOfRange(4, data.size)
                if (frameFlags and 2 != 0) data = resync(data)
            }
            runCatching { frame(id, data, tags) }
        }
        return end
    }

    private fun frame(id: String, d: ByteArray, tags: Tags) {
        val key = when (id) {
            "TIT2", "TT2" -> "TITLE"; "TPE1", "TP1" -> "ARTIST"; "TALB", "TAL" -> "ALBUM"; "TPE2", "TP2" -> "ALBUMARTIST"
            "TRCK", "TRK" -> "TRACKNUMBER"; "TPOS", "TPA" -> "DISCNUMBER"; "TYER", "TDRC", "TYE" -> "DATE"; "TCON", "TCO" -> "GENRE"
            else -> null
        }
        when {
            key != null -> {
                val value = text(d, 1, d.size, d.u8(0)).split('\u0000').filter { it.isNotBlank() }.joinToString(", ")
                tags.comment(key, if (key == "GENRE") genre(value) else value)
            }
            id == "TXXX" || id == "TXX" -> {
                val split = terminator(d, 1, d.u8(0))
                tags.comment(text(d, 1, split, d.u8(0)), text(d, split + width(d.u8(0)), d.size, d.u8(0)))
            }
            id == "USLT" || id == "ULT" -> {
                val split = terminator(d, 4, d.u8(0))
                tags.comment("LYRICS", text(d, split + width(d.u8(0)), d.size, d.u8(0)))
            }
            id == "APIC" -> {
                val mimeEnd = terminator(d, 1, 0)
                val from = terminator(d, mimeEnd + 2, d.u8(0)) + width(d.u8(0))
                tags.offer(d.u8(mimeEnd + 1), d.ascii(1, mimeEnd - 1), d.copyOfRange(from, d.size))
            }
            id == "PIC" -> {
                val from = terminator(d, 5, d.u8(0)) + width(d.u8(0))
                tags.offer(d.u8(4), if (d.ascii(1, 3) == "PNG") "image/png" else "image/jpeg", d.copyOfRange(from, d.size))
            }
        }
    }

    private fun genre(v: String): String {
        val n = Regex("^\\(?(\\d{1,3})\\)?").find(v) ?: return v
        val rest = v.substring(n.range.last + 1).trim()
        return rest.ifEmpty { GENRES.getOrNull(n.groupValues[1].toInt()) ?: "" }
    }

    private val GENRES = ("Blues,Classic Rock,Country,Dance,Disco,Funk,Grunge,Hip-Hop,Jazz,Metal,New Age,Oldies,Other,Pop,R&B,Rap,Reggae,Rock,Techno," +
        "Industrial,Alternative,Ska,Death Metal,Pranks,Soundtrack,Euro-Techno,Ambient,Trip-Hop,Vocal,Jazz+Funk,Fusion,Trance,Classical,Instrumental,Acid,House").split(',')

    private fun width(encoding: Int) = if (encoding == 1 || encoding == 2) 2 else 1

    private fun terminator(d: ByteArray, from: Int, encoding: Int): Int {
        val w = width(encoding)
        var i = from
        while (i + w <= d.size) {
            if (d[i] == 0.toByte() && (w == 1 || d[i + 1] == 0.toByte())) return i
            i += w
        }
        return d.size
    }

    private fun text(d: ByteArray, from: Int, to: Int, encoding: Int): String {
        if (from >= to) return ""
        val charset: Charset = when (encoding) { 1 -> Charsets.UTF_16; 2 -> Charsets.UTF_16BE; 3 -> Charsets.UTF_8; else -> Charsets.ISO_8859_1 }
        return String(d, from, to - from, charset).replace("\uFEFF", "").trimEnd('\u0000')
    }

    private fun synchsafe(b: ByteArray, i: Int) = (b.u8(i) and 127 shl 21) or (b.u8(i + 1) and 127 shl 14) or (b.u8(i + 2) and 127 shl 7) or (b.u8(i + 3) and 127)

    private fun resync(b: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(b.size)
        var i = 0
        while (i < b.size) { out.write(b[i].toInt()); if (b.u8(i) == 0xFF && i + 1 < b.size && b[i + 1] == 0.toByte()) i++; i++ }
        return out.toByteArray()
    }

    /** Counts every frame. A point about twice a second is kept. */
    fun index(src: ByteSource): Mp3Index? {
        val head = src.read(0, 10)
        var at = if (head.size == 10 && head.ascii(0, 3) == "ID3") 10L + (6..9).fold(0) { a, i -> a shl 7 or (head.u8(i) and 0x7F) } else 0L
        var chunk = ByteArray(0)
        var base = 0L
        val positions = ArrayList<Long>()
        val times = ArrayList<Long>()
        var samples = 0L
        var kept = Long.MIN_VALUE / 2
        var end = 0L
        var first = true
        var lost = 0
        while (true) {
            if (at < base || at + 4 > base + chunk.size) { base = at; chunk = src.read(at, 1 shl 20); if (chunk.size < 4) break }
            val i = (at - base).toInt()
            val b1 = chunk.u8(i + 1); val b2 = chunk.u8(i + 2)
            val version = b1 shr 3 and 3
            val bits = (if (version == 3) V1 else V2).getOrNull((b2 shr 4) - 1)
            if (chunk.u8(i) != 0xFF || b1 and 0xE6 != 0xE2 || version == 1 || b2 and 12 == 12 || bits == null) {
                // Not a frame of layer 3. A little rubbish is skipped; a lot means that this is something else.
                if (++lost > 8192) break
                at++
                continue
            }
            val rate = intArrayOf(44100, 48000, 32000)[b2 shr 2 and 3] shr (if (version == 3) 0 else if (version == 2) 1 else 2)
            val perFrame = if (version == 3) 1152 else 576
            if (first) {
                first = false
                // A first frame with a seek table holds no music and does not count.
                val table = i + 4 + if (version == 3) (if (chunk.u8(i + 3) shr 6 == 3) 17 else 32) else if (chunk.u8(i + 3) shr 6 == 3) 9 else 17
                if (chunk.ascii(table, 4) in setOf("Xing", "Info") || chunk.ascii(i + 36, 4) == "VBRI") {
                    at += perFrame / 8 * bits * 1000 / rate + (b2 shr 1 and 1)
                    continue
                }
            }
            val time = samples * 1_000_000 / rate
            samples += perFrame
            end = samples * 1_000_000 / rate
            if (positions.isEmpty() || time - kept >= 500_000) { positions += at; times += time; kept = time }
            at += perFrame / 8 * bits * 1000 / rate + (b2 shr 1 and 1)
        }
        return if (positions.isEmpty()) null else Mp3Index(positions.toLongArray(), times.toLongArray(), end)
    }
    private val V1 = intArrayOf(32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
    private val V2 = intArrayOf(8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)

    /** Sample rate and a duration (exact when a Xing header is there) from the first MPEG frame. */
    fun mpeg(src: ByteSource, start: Long, tags: Tags) {
        val b = src.read(start, 8192)
        var i = 0
        while (i + 4 < b.size && !(b.u8(i) == 0xFF && b.u8(i + 1) and 0xE0 == 0xE0 && b.u8(i + 2) and 0x0C != 0x0C && b.u8(i + 2) shr 4 !in setOf(0, 15))) i++
        if (i + 200 > b.size) return
        val v1 = b.u8(i + 1) shr 3 and 3 == 3
        val rate = intArrayOf(44100, 48000, 32000)[b.u8(i + 2) shr 2 and 3] / when (b.u8(i + 1) shr 3 and 3) { 3 -> 1; 2 -> 2; else -> 4 }
        tags.sampleRate = rate
        val mono = b.u8(i + 3) shr 6 == 3
        tags.channels = if (mono) 1 else 2
        val x = i + 4 + if (v1) (if (mono) 17 else 32) else (if (mono) 9 else 17)
        if (b.ascii(x, 4) in setOf("Xing", "Info") && b.u8(x + 7) and 1 != 0)
            tags.duration = b.be32(x + 8).toDouble() * (if (v1) 1152 else 576) / rate
    }
}

internal object Ogg {
    fun read(src: ByteSource, tags: Tags) {
        val packets = packets(src, 2)
        val id = packets.getOrNull(0) ?: return
        val comments = packets.getOrNull(1)
        var preSkip = 0
        when {
            id.ascii(0, 8) == "OpusHead" && id.size >= 16 -> {
                tags.codec = "Opus"; tags.sampleRate = 48_000; tags.channels = id.u8(9); preSkip = id.le16(10)
                comments?.let { Flac.comments(it.copyOfRange(8.coerceAtMost(it.size), it.size), tags) }
            }
            id.ascii(1, 6) == "vorbis" && id.size >= 16 -> {
                tags.codec = "OGG"; tags.channels = id.u8(11); tags.sampleRate = id.le32(12)
                comments?.let { Flac.comments(it.copyOfRange(7.coerceAtMost(it.size), it.size), tags) }
            }
            id.ascii(1, 4) == "FLAC" -> { tags.codec = "FLAC"; tags.lossless = true; comments?.let { Flac.comments(it.copyOfRange(4.coerceAtMost(it.size), it.size), tags) } }
            else -> return
        }
        // The last page carries the total sample count.
        val tail = src.read(maxOf(0, src.size - 65_536), 65_536)
        for (i in tail.size - 14 downTo 0) if (tail.ascii(i, 4) == "OggS") {
            val granule = (tail.le32(i + 6).toLong() and 0xFFFFFFFFL) or (tail.le32(i + 10).toLong() shl 32)
            tags.sampleRate?.let { if (granule > 0 && it > 0) tags.duration = (granule - preSkip).toDouble() / it }
            break
        }
    }

    private fun packets(src: ByteSource, count: Int): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        var packet = java.io.ByteArrayOutputStream()
        var at = 0L
        while (out.size < count && packet.size() < MAX_BLOCK) {
            val h = src.read(at, 27 + 255)
            if (h.size < 27 || h.ascii(0, 4) != "OggS") break
            val segments = h.u8(26)
            if (h.size < 27 + segments) break
            val total = (0 until segments).sumOf { h.u8(27 + it) }
            val body = src.read(at + 27 + segments, total)
            var p = 0
            for (s in 0 until segments) {
                val n = h.u8(27 + s)
                if (p + n > body.size) return out
                packet.write(body, p, n)
                p += n
                if (n < 255) { out += packet.toByteArray(); packet = java.io.ByteArrayOutputStream(); if (out.size == count) return out }
            }
            at += 27 + segments + total
        }
        return out
    }
}

object Riff {
    fun wav(src: ByteSource, tags: Tags) {
        tags.codec = "WAV"
        tags.lossless = true
        var at = 12L
        var byteRate = 0
        while (at + 8 <= src.size) {
            val h = src.read(at, 8)
            if (h.size < 8) return
            val n = h.le32(4).toLong() and 0xFFFFFFFFL
            when (h.ascii(0, 4)) {
                "fmt " -> src.read(at + 8, 16).let {
                    if (it.size == 16) { tags.channels = it.le16(2); tags.sampleRate = it.le32(4); byteRate = it.le32(8); tags.bitDepth = it.le16(14) }
                }
                "data" -> if (byteRate > 0) tags.duration = minOf(n, src.size - at - 8).toDouble() / byteRate
                "id3 ", "ID3 " -> Id3.read(src, at + 8, tags)
                "LIST" -> if (n in 4..1_000_000) info(src.read(at + 8, n.toInt()), tags)
            }
            at += 8 + n + (n and 1)
        }
    }

    private fun info(b: ByteArray, tags: Tags) {
        if (b.ascii(0, 4) != "INFO") return
        var i = 4
        while (i + 8 <= b.size) {
            val n = b.le32(i + 4)
            if (n < 0 || n > b.size - i - 8) return
            val key = when (b.ascii(i, 4)) { "INAM" -> "TITLE"; "IART" -> "ARTIST"; "IPRD" -> "ALBUM"; "ICRD" -> "DATE"; "IGNR" -> "GENRE"; "IPRT", "ITRK" -> "TRACKNUMBER"; else -> null }
            if (key != null) tags.comment(key, decode(b.copyOfRange(i + 8, i + 8 + n)))
            i += 8 + n + (n and 1)
        }
    }

    /** What the player's AIFF extractor needs. */
    class AiffLayout(val channels: Int, val sampleRate: Int, val bitDepth: Int, val littleEndian: Boolean, val dataStart: Long, val dataSize: Long)

    fun aiff(src: ByteSource, tags: Tags): AiffLayout? {
        tags.codec = "AIFF"
        tags.lossless = true
        var at = 12L
        var channels = 0; var rate = 0; var bits = 0; var little = false
        var start = -1L; var size = 0L
        var name = ""; var author = ""
        while (at + 8 <= src.size) {
            val h = src.read(at, 8)
            if (h.size < 8) break
            val n = h.be32(4).toLong() and 0xFFFFFFFFL
            when (h.ascii(0, 4)) {
                "COMM" -> src.read(at + 8, minOf(n, 64).toInt()).let { c ->
                    if (c.size >= 18) {
                        channels = c.be16(0); bits = c.be16(6); rate = extended(c)
                        if (c.size >= 22) when (c.ascii(18, 4)) { "sowt" -> little = true; "NONE", "twos", "in24", "in32" -> {}; else -> return null }
                    }
                }
                "SSND" -> src.read(at + 8, 4).let { if (it.size == 4) { val skip = it.be32(0); start = at + 16 + skip; size = minOf(n - 8 - skip, src.size - start) } }
                "ID3 ", "id3 " -> Id3.read(src, at + 8, tags)
                "NAME" -> if (n < 4096) name = decode(src.read(at + 8, n.toInt()))
                "AUTH" -> if (n < 4096) author = decode(src.read(at + 8, n.toInt()))
            }
            at += 8 + n + (n and 1)
        }
        // ID3 inside the file is richer, so plain chunks only fill gaps.
        tags.comment("TITLE", name)
        if (tags.artist == null) tags.comment("ARTIST", author)
        if (channels == 0 || rate <= 0 || start < 0 || bits !in setOf(8, 16, 24, 32)) return null
        tags.channels = channels; tags.sampleRate = rate; tags.bitDepth = bits
        tags.duration = size.toDouble() / (channels * bits / 8) / rate
        return AiffLayout(channels, rate, bits, little, start, size)
    }

    /** RIFF and AIFF text has no declared encoding: UTF-8 when valid, otherwise Latin-1. */
    private fun decode(b: ByteArray) =
        runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(b)).toString() }.getOrElse { String(b, Charsets.ISO_8859_1) }

    /** 80-bit IEEE extended sample rate. */
    private fun extended(c: ByteArray): Int {
        val exponent = (c.be16(8) and 0x7FFF) - 16383
        val mantissa = c.be64(10)
        return if (exponent !in 0..62) 0 else (mantissa ushr (63 - exponent)).toInt()
    }
}

/** Public door to the AIFF layout for the player module. */
fun aiffLayout(src: ByteSource) = Riff.aiff(src, Tags())
