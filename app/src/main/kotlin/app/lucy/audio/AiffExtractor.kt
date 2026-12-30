@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.lucy.audio

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import kotlin.math.pow

/** AIFF and AIFC (uncompressed). Media3 has no extractor for them. */
class AiffExtractor : Extractor {
    private lateinit var output: ExtractorOutput
    private lateinit var track: TrackOutput
    private var channels = 0
    private var rate = 0
    private var bits = 0
    private var little = false
    private var dataStart = -1L
    private var dataEnd = -1L
    private var timeUs = 0L
    private var frames = 0L
    private val frameSize get() = channels * bits / 8

    override fun sniff(input: ExtractorInput): Boolean {
        val b = ByteArray(12)
        return input.peekFully(b, 0, 12, true) && String(b, 0, 4, Charsets.ISO_8859_1) == "FORM" && String(b, 8, 4, Charsets.ISO_8859_1).let { it == "AIFF" || it == "AIFC" }
    }

    override fun init(output: ExtractorOutput) {
        this.output = output
        track = output.track(0, C.TRACK_TYPE_AUDIO)
        output.endTracks()
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (dataStart < 0) return header(input)
        if (input.position < dataStart) { input.skipFully((dataStart - input.position).toInt()) }
        val want = minOf(4096L * frameSize, dataEnd - input.position).toInt() / frameSize * frameSize
        if (want <= 0) return Extractor.RESULT_END_OF_INPUT
        val b = ByteArray(want)
        var got = 0
        while (got < want) {
            val n = input.read(b, got, want - got)
            if (n == C.RESULT_END_OF_INPUT) break
            got += n
        }
        got = got / frameSize * frameSize
        if (got == 0) return Extractor.RESULT_END_OF_INPUT
        if (!little) swap(b, got, bits / 8)
        track.sampleData(ParsableByteArray(b, got), got)
        track.sampleMetadata(timeUs + frames * 1_000_000 / rate, C.BUFFER_FLAG_KEY_FRAME, got, 0, null)
        frames += got / frameSize
        return Extractor.RESULT_CONTINUE
    }

    private fun header(input: ExtractorInput): Int {
        if (input.position == 0L) input.skipFully(12)
        val h = ParsableByteArray(8)
        if (!input.readFully(h.data, 0, 8, true)) throw ParserException.createForMalformedContainer("No sound data in this AIFF file", null)
        val type = h.readString(4)
        val size = h.readUnsignedInt()
        when (type) {
            "COMM" -> {
                val c = ParsableByteArray(size.toInt())
                input.readFully(c.data, 0, size.toInt())
                channels = c.readUnsignedShort()
                c.skipBytes(4)
                bits = c.readUnsignedShort()
                val exponent = (c.readUnsignedShort() and 0x7FFF) - 16383
                rate = (c.readLong().toULong().toDouble() * 2.0.pow(exponent - 63)).toInt()
                if (size >= 22) when (val codec = c.readString(4)) {
                    "sowt" -> little = true
                    "NONE", "twos", "in24", "in32" -> {}
                    else -> throw ParserException.createForUnsupportedContainerFeature("AIFC codec $codec")
                }
                if (size and 1 == 1L) input.skipFully(1)
            }
            "SSND" -> {
                if (channels == 0 || rate <= 0 || bits !in ENCODINGS) throw ParserException.createForUnsupportedContainerFeature("AIFF with $bits bits")
                input.readFully(h.data, 0, 8)
                h.position = 0
                val offset = h.readInt()
                dataStart = input.position + offset
                dataEnd = dataStart + size - 8 - offset
                if (input.length != C.LENGTH_UNSET.toLong()) dataEnd = minOf(dataEnd, input.length)
                val total = (dataEnd - dataStart) / frameSize
                track.format(
                    Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setChannelCount(channels).setSampleRate(rate)
                        .setPcmEncoding(ENCODINGS.getValue(bits)).setAverageBitrate(rate * frameSize * 8).setMaxInputSize(4096 * frameSize).build(),
                )
                output.seekMap(object : SeekMap {
                    override fun isSeekable() = true
                    override fun getDurationUs() = total * 1_000_000 / rate
                    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
                        val frame = (timeUs * rate / 1_000_000).coerceIn(0, total)
                        return SeekMap.SeekPoints(SeekPoint(frame * 1_000_000 / rate, dataStart + frame * frameSize))
                    }
                })
            }
            else -> input.skipFully((size + (size and 1)).toInt())
        }
        return Extractor.RESULT_CONTINUE
    }

    override fun seek(position: Long, timeUs: Long) {
        frames = 0
        if (dataStart >= 0 && position > dataStart) this.timeUs = (position - dataStart) / frameSize * 1_000_000 / rate
        else this.timeUs = 0
        if (position == 0L) { dataStart = -1 }
    }

    override fun release() {}

    companion object {
        private val ENCODINGS = mapOf(16 to C.ENCODING_PCM_16BIT, 24 to C.ENCODING_PCM_24BIT, 32 to C.ENCODING_PCM_32BIT)

        fun swap(b: ByteArray, length: Int, width: Int) {
            var i = 0
            while (i < length) {
                for (k in 0 until width / 2) { val t = b[i + k]; b[i + k] = b[i + width - 1 - k]; b[i + width - 1 - k] = t }
                i += width
            }
        }
    }
}
