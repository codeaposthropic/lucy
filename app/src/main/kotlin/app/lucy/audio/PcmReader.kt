package app.lucy.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.media3.common.C
import app.lucy.core.dsp.AlacDecoder
import app.lucy.core.tags.ByteSource
import app.lucy.core.tags.Mp4
import app.lucy.core.tags.aiffLayout
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** An open file on any local storage provider. */
class FileSource(context: Context, uri: Uri) : ByteSource, AutoCloseable {
    private val descriptor: ParcelFileDescriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException("Can't open the file")
    private val channel = FileInputStream(descriptor.fileDescriptor).channel
    override val size: Long = channel.size()

    override fun read(position: Long, length: Int): ByteArray {
        val want = minOf(length.toLong(), size - position)
        if (want <= 0 || position < 0) return ByteArray(0)
        val b = ByteBuffer.allocate(want.toInt())
        while (b.hasRemaining()) if (channel.read(b, position + b.position()) < 0) break
        return if (b.hasRemaining()) b.array().copyOf(b.position()) else b.array()
    }

    override fun close() = descriptor.close()
}

fun interface PcmConsumer {
    /** Interleaved floats. Return false to stop early. */
    fun accept(data: FloatArray, frames: Int, channels: Int, sampleRate: Int): Boolean
}

/** Decodes a file as fast as it can, for the import check and the waveform. Throws when it is not playable. */
object PcmReader {
    fun decode(context: Context, uri: Uri, codec: String, consumer: PcmConsumer) = when (codec) {
        "ALAC" -> FileSource(context, uri).use { alac(it, consumer) }
        "AIFF" -> FileSource(context, uri).use { aiff(it, consumer) }
        else -> platform(context, uri, consumer)
    }

    private fun alac(src: ByteSource, consumer: PcmConsumer) {
        val table = Mp4.alac(src) ?: throw IOException("Damaged ALAC file")
        val decoder = AlacDecoder(table.cookie)
        val pcm = ByteArray(decoder.maxOutputSize)
        val buffer = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        val out = FloatArray(decoder.frameLength * decoder.channels)
        for (i in table.sizes.indices) {
            val packet = src.read(table.offsets[i], table.sizes[i])
            val samples = decoder.decode(packet, packet.size, pcm) / decoder.outputBytes
            LucyAudioSink.toFloat(buffer, AlacRenderer.encodingOf(decoder), samples, out, 0)
            if (!consumer.accept(out, samples / decoder.channels, decoder.channels, decoder.sampleRate)) return
        }
    }

    private fun aiff(src: ByteSource, consumer: PcmConsumer) {
        val l = aiffLayout(src) ?: throw IOException("Unsupported AIFF file")
        val width = l.bitDepth / 8
        val encoding = when (width) { 2 -> C.ENCODING_PCM_16BIT; 3 -> C.ENCODING_PCM_24BIT; 4 -> C.ENCODING_PCM_32BIT; else -> throw IOException("Unsupported AIFF file") }
        val block = 8192 * width * l.channels
        val out = FloatArray(8192 * l.channels)
        var at = 0L
        while (at < l.dataSize) {
            val b = src.read(l.dataStart + at, minOf(block.toLong(), l.dataSize - at).toInt())
            if (b.isEmpty()) return
            if (!l.littleEndian) AiffExtractor.swap(b, b.size / width * width, width)
            val samples = b.size / width
            LucyAudioSink.toFloat(ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN), encoding, samples, out, 0)
            if (!consumer.accept(out, samples / l.channels, l.channels, l.sampleRate)) return
            at += b.size
        }
    }

    private fun platform(context: Context, uri: Uri, consumer: PcmConsumer) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val index = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                ?: throw IOException("No audio in this file")
            extractor.selectTrack(index)
            val format = extractor.getTrackFormat(index)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) format.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).apply { configure(format, null, null, 0); start() }
            val info = MediaCodec.BufferInfo()
            var fed = false
            var out = FloatArray(0)
            var idle = 0
            while (true) {
                if (!fed) {
                    val i = codec.dequeueInputBuffer(5_000)
                    if (i >= 0) {
                        val n = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); fed = true }
                        else { codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0); extractor.advance() }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 5_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) codec.outputFormat.let {
                    channels = it.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    rate = it.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    encoding = if (it.containsKey(MediaFormat.KEY_PCM_ENCODING)) it.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                }
                if (o < 0) { if (++idle > 600) throw IOException("The decoder stopped responding"); continue }
                idle = 0
                val b = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                b.position(info.offset)
                val width = when (encoding) { AudioFormat.ENCODING_PCM_FLOAT -> 4; AudioFormat.ENCODING_PCM_8BIT -> 1; C.ENCODING_PCM_24BIT -> 3; C.ENCODING_PCM_32BIT -> 4; else -> 2 }
                val samples = info.size / width
                if (out.size < samples) out = FloatArray(samples)
                LucyAudioSink.toFloat(b, encoding, samples, out, 0)
                codec.releaseOutputBuffer(o, false)
                if (samples > 0 && !consumer.accept(out, samples / channels, channels, rate)) return
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            }
        } finally {
            runCatching { codec?.stop() }
            codec?.release()
            extractor.release()
        }
    }
}
