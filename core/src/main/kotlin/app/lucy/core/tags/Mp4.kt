package app.lucy.core.tags

/** MP4/M4A: iTunes tags, and enough of the sample table to decode ALAC without the platform. */
object Mp4 {
    private class Box(val type: String, val body: Long, val end: Long)

    private fun boxes(src: ByteSource, from: Long, to: Long): List<Box> {
        val out = ArrayList<Box>()
        var at = from
        while (at + 8 <= to && out.size < 4096) {
            val h = src.read(at, 16)
            if (h.size < 8) break
            var n = h.be32(0).toLong() and 0xFFFFFFFFL
            var header = 8
            if (n == 1L && h.size == 16) { n = h.be64(8); header = 16 }
            if (n == 0L) n = to - at
            if (n < header || at + n > to) break
            out += Box(h.ascii(4, 4), at + header, at + n)
            at += n
        }
        return out
    }

    private fun List<Box>.one(type: String) = firstOrNull { it.type == type }
    private fun Box.kids(src: ByteSource, skip: Int = 0) = boxes(src, body + skip, end)
    private fun Box.bytes(src: ByteSource) = src.read(body, minOf(end - body, MAX_BLOCK.toLong()).toInt())

    fun read(src: ByteSource, tags: Tags) {
        tags.codec = "AAC"
        val moov = boxes(src, 0, src.size).one("moov") ?: return
        val kids = moov.kids(src)
        audio(src, moov)?.let { (_, entry, mdhd) ->
            tags.sampleRate = mdhd.first
            tags.duration = mdhd.second.toDouble() / mdhd.first
            tags.channels = entry.channels
            if (entry.type == "alac") {
                tags.codec = "ALAC"; tags.lossless = true
                entry.cookie?.let { if (it.size >= 24) { tags.bitDepth = it.u8(5); tags.channels = it.u8(9); tags.sampleRate = it.be32(20) } }
            } else if (entry.type == "fLaC") { tags.codec = "FLAC"; tags.lossless = true; tags.bitDepth = entry.bits }
            else if (entry.type == "Opus") tags.codec = "Opus"
        }
        val meta = kids.one("udta")?.kids(src)?.one("meta") ?: kids.one("meta") ?: return
        val ilst = meta.kids(src, 4).one("ilst") ?: meta.kids(src).one("ilst") ?: return
        for (item in ilst.kids(src)) runCatching { tag(src, item, tags) }
    }

    private fun tag(src: ByteSource, item: Box, tags: Tags) {
        val parts = item.kids(src)
        val data = parts.one("data")?.bytes(src) ?: return
        if (data.size < 8) return
        val value = data.copyOfRange(8, data.size)
        fun text() = String(value, Charsets.UTF_8)
        when (item.type) {
            "\u00A9nam" -> tags.comment("TITLE", text())
            "\u00A9ART" -> tags.comment("ARTIST", text())
            "\u00A9alb" -> tags.comment("ALBUM", text())
            "aART" -> tags.comment("ALBUMARTIST", text())
            "\u00A9gen" -> tags.comment("GENRE", text())
            "\u00A9day" -> tags.comment("DATE", text())
            "\u00A9lyr" -> tags.comment("LYRICS", text())
            "trkn" -> if (value.size >= 4) tags.comment("TRACKNUMBER", "${value.be16(2)}")
            "disk" -> if (value.size >= 4) tags.comment("DISCNUMBER", "${value.be16(2)}")
            "covr" -> tags.offer(3, if (data.be32(0) == 14) "image/png" else "image/jpeg", value)
            "----" -> parts.one("name")?.bytes(src)?.let { if (it.size > 4) tags.comment(String(it, 4, it.size - 4, Charsets.UTF_8), text()) }
        }
    }

    private class Entry(val type: String, val channels: Int, val bits: Int, val cookie: ByteArray?)

    /** The first sound track: its stbl, sample entry, and (timescale, duration). */
    private fun audio(src: ByteSource, moov: Box): Triple<Box, Entry, Pair<Int, Long>>? {
        for (trak in moov.kids(src).filter { it.type == "trak" }) {
            val mdia = trak.kids(src).one("mdia")?.kids(src) ?: continue
            if (mdia.one("hdlr")?.bytes(src)?.ascii(8, 4) != "soun") continue
            val mdhd = mdia.one("mdhd")?.bytes(src) ?: continue
            val time = if (mdhd.u8(0) == 1) mdhd.be32(20) to mdhd.be64(24) else mdhd.be32(12) to (mdhd.be32(16).toLong() and 0xFFFFFFFFL)
            val stbl = mdia.one("minf")?.kids(src)?.one("stbl") ?: continue
            val sample = stbl.kids(src).one("stsd")?.kids(src, 8)?.firstOrNull() ?: continue
            val fixed = src.read(sample.body, 28)
            if (fixed.size < 28 || time.first <= 0) continue
            val extra = when (fixed.be16(8)) { 1 -> 16; 2 -> 36; else -> 0 }
            val cookie = if (sample.type == "alac") sample.kids(src, 28 + extra).one("alac")?.bytes(src)?.let { if (it.size > 4) it.copyOfRange(4, it.size) else null } else null
            return Triple(stbl, Entry(sample.type, fixed.be16(16), fixed.be16(18), cookie), time)
        }
        return null
    }

    class Alac(val cookie: ByteArray, val offsets: LongArray, val sizes: IntArray)

    /** Null unless the file holds an ALAC track with a sound sample table. */
    fun alac(src: ByteSource): Alac? {
        val moov = boxes(src, 0, src.size).one("moov") ?: return null
        val (stbl, entry, _) = audio(src, moov) ?: return null
        val cookie = entry.cookie ?: return null
        val t = stbl.kids(src)
        val stsz = t.one("stsz")?.bytes(src) ?: return null
        val stsc = t.one("stsc")?.bytes(src) ?: return null
        val wide = t.one("co64")?.bytes(src)
        val stco = wide ?: t.one("stco")?.bytes(src) ?: return null
        val count = stsz.be32(8)
        val fixed = stsz.be32(4)
        if (count < 0 || fixed == 0 && stsz.size < 12 + count * 4L) return null
        val sizes = IntArray(count) { if (fixed != 0) fixed else stsz.be32(12 + it * 4) }
        val offsets = LongArray(count)
        val chunks = stco.be32(4)
        val runs = stsc.be32(4)
        var sample = 0
        var run = 0
        for (chunk in 0 until chunks) {
            while (run + 1 < runs && stsc.be32(8 + (run + 1) * 12) <= chunk + 1) run++
            var at = if (wide != null) stco.be64(8 + chunk * 8) else stco.be32(8 + chunk * 4).toLong() and 0xFFFFFFFFL
            repeat(stsc.be32(8 + run * 12 + 4)) {
                if (sample < count) { offsets[sample] = at; at += sizes[sample]; sample++ }
            }
        }
        return if (sample == count && count > 0) Alac(cookie, offsets, sizes) else null
    }
}
