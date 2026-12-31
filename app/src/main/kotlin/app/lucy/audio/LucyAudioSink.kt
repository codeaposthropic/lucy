@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.lucy.audio

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Timeline
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import app.lucy.core.ReplayGain
import app.lucy.core.dsp.DspChain
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Runs [DspChain] between the decoder and Media3's own sink, in 32-bit float from end to end.
 *
 * It sits here, and not in an AudioProcessor, because Media3 skips app processors for float output
 * and reduces everything to 16 bit when they are used. Encoder delay and padding are trimmed here
 * too, so filters and limiter run straight across a gapless join.
 */
class LucyAudioSink(sink: AudioSink, private val bus: AudioBus) : ForwardingAudioSink(sink) {
    private var pcm = false
    private var encoding = C.ENCODING_INVALID
    private var channels = 0
    private var chain: DspChain? = null
    private var gain: ReplayGain? = null

    /** Frames still to drop: encoder delay of this track. */
    private var trimStart = 0
    /** Frames still to drop from the chain's own look-ahead after a flush. */
    private var prime = 0
    /** The newest [holdBack] frames stay here, because they may turn out to be padding. */
    private var held = FloatArray(0)
    private var heldFrames = 0
    private var holdBack = 0

    private var source: ByteBuffer? = null
    private var pending: ByteBuffer? = null
    private var work = FloatArray(0)
    private var output: ByteBuffer = ByteBuffer.allocateDirect(0)
    private var firstTimeUs = C.TIME_UNSET
    private var drained = false

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        val format = audioSinkConfig.format
        pcm = format.sampleMimeType == MimeTypes.AUDIO_RAW && Util.isEncodingLinearPcm(format.pcmEncoding)
        if (!pcm) return super.configure(audioSinkConfig)

        gain = bus.gainInfo(mediaIdOf(audioSinkConfig))
        // What is still held belongs to the end of the previous track: it was padding.
        heldFrames = 0
        encoding = format.pcmEncoding
        trimStart = format.encoderDelay.coerceAtLeast(0)
        holdBack = format.encoderPadding.coerceAtLeast(0)
        channels = format.channelCount
        if (held.size < holdBack * channels) held = FloatArray(holdBack * channels)
        val current = chain
        if (current == null || current.sampleRate != format.sampleRate || current.channels != channels) {
            chain = DspChain(format.sampleRate, channels).also { prime = it.latencyFrames }
        }
        bus.format.value = format.sampleRate to depthName(encoding)
        val float = format.buildUpon().setPcmEncoding(C.ENCODING_PCM_FLOAT).setEncoderDelay(0).setEncoderPadding(0).build()
        super.configure(
            AudioSink.AudioSinkConfig.Builder(float)
                .setOutputChannelMapping(audioSinkConfig.outputChannelMapping)
                .setTimeline(audioSinkConfig.timeline)
                .setMediaPeriodId(audioSinkConfig.mediaPeriodId)
                .build(),
        )
    }

    override fun getFormatSupport(format: Format): Int = super.getFormatSupport(asFloat(format))
    override fun supportsFormat(format: Format): Boolean = super.supportsFormat(asFloat(format))

    private fun asFloat(f: Format) =
        if (f.sampleMimeType == MimeTypes.AUDIO_RAW && Util.isEncodingLinearPcm(f.pcmEncoding)) f.buildUpon().setPcmEncoding(C.ENCODING_PCM_FLOAT).build() else f

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        val chain = chain
        if (!pcm || chain == null) return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        if (source !== buffer || pending == null) {
            if (firstTimeUs == C.TIME_UNSET) firstTimeUs = presentationTimeUs
            drained = false
            source = buffer
            lastTimeUs = presentationTimeUs + buffer.remaining() / Util.getPcmFrameSize(encoding, channels) * 1_000_000L / chain.sampleRate
            pending = render(chain, buffer)
        }
        val out = pending!!
        if (out.hasRemaining()) {
            // The first audible buffer keeps the time of the first decoded one, trimmed or not.
            val time = if (firstTimeUs == FIRST_SENT) presentationTimeUs else firstTimeUs
            if (!super.handleBuffer(out, time, encodedAccessUnitCount)) return false
            firstTimeUs = FIRST_SENT
        }
        buffer.position(buffer.limit())
        pending = null
        source = null
        return true
    }

    private fun render(chain: DspChain, buffer: ByteBuffer): ByteBuffer {
        val bytes = buffer.remaining()
        val bytesPerFrame = Util.getPcmFrameSize(encoding, channels)
        var frames = bytes / bytesPerFrame
        // Layout of `work`: held frames from last time, then this buffer.
        val room = (heldFrames + frames) * channels
        if (work.size < room) work = FloatArray(room)
        System.arraycopy(held, 0, work, 0, heldFrames * channels)
        toFloat(buffer, encoding, frames * channels, work, heldFrames * channels)
        frames += heldFrames

        var start = 0
        if (trimStart > 0) {
            start = minOf(trimStart, frames)
            trimStart -= start
        }
        val keep = minOf(holdBack, frames - start)
        val ready = frames - start - keep
        System.arraycopy(work, (start + ready) * channels, held, 0, keep * channels)
        heldFrames = keep
        if (start > 0) System.arraycopy(work, start * channels, work, 0, ready * channels)

        chain.process(work, ready, bus.params, bus.gainDb(gain))
        bus.limiterDb = chain.reductionDb
        val skip = minOf(prime, ready)
        prime -= skip
        return emit(work, skip, ready - skip)
    }

    private fun emit(data: FloatArray, from: Int, frames: Int): ByteBuffer {
        val size = frames * channels * 4
        if (output.capacity() < size) output = ByteBuffer.allocateDirect(size * 2).order(ByteOrder.nativeOrder())
        output.clear()
        output.asFloatBuffer().put(data, from * channels, frames * channels)
        output.limit(size)
        if (frames > 0) {
            if (from > 0) System.arraycopy(data, from * channels, data, 0, frames * channels)
            bus.tap.sampleRate = chain!!.sampleRate
            bus.tap.write(data, frames, channels)
        }
        return output
    }

    override fun playToEndOfStream() {
        val chain = chain
        if (pcm && chain != null && firstTimeUs != C.TIME_UNSET && !drained) {
            if (pending == null) {
                val tail = chain.drain(bus.params)
                pending = emit(tail, prime, chain.latencyFrames - prime)
            }
            if (pending!!.hasRemaining() && !super.handleBuffer(pending!!, lastTimeUs, 1)) return
            pending = null
            drained = true
            chain.reset()
            prime = chain.latencyFrames
        }
        super.playToEndOfStream()
    }

    /** End of the newest buffer. The tail is 1.6 ms, far inside Media3's 200 ms tolerance. */
    private var lastTimeUs = 0L

    override fun isEnded(): Boolean = (!pcm || drained || firstTimeUs == C.TIME_UNSET) && super.isEnded()
    override fun hasPendingData(): Boolean = pending?.hasRemaining() == true || super.hasPendingData()

    override fun flush() {
        clear()
        super.flush()
    }

    override fun reset() {
        clear()
        super.reset()
    }

    private fun clear() {
        pending = null
        source = null
        heldFrames = 0
        firstTimeUs = C.TIME_UNSET
        drained = false
        chain?.let { it.reset(); prime = it.latencyFrames }
    }

    private fun mediaIdOf(config: AudioSink.AudioSinkConfig): String? {
        val id = config.mediaPeriodId ?: return null
        val index = config.timeline.getIndexOfPeriod(id.periodUid)
        if (index == C.INDEX_UNSET) return null
        val window = config.timeline.getPeriod(index, Timeline.Period()).windowIndex
        return config.timeline.getWindow(window, Timeline.Window()).mediaItem.mediaId
    }

    companion object {
        private const val FIRST_SENT = Long.MIN_VALUE + 7

        fun depthName(encoding: Int) = when (encoding) {
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> "16-bit"
            C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> "24-bit"
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> "32-bit"
            C.ENCODING_PCM_8BIT -> "8-bit"
            else -> "float"
        }

        /** Converts [count] samples from the buffer's position without moving it. */
        fun toFloat(b: ByteBuffer, encoding: Int, count: Int, out: FloatArray, at: Int) {
            val p = b.position()
            when (encoding) {
                C.ENCODING_PCM_16BIT -> for (i in 0 until count) out[at + i] = b.getShort(p + i * 2) / 32768f
                C.ENCODING_PCM_FLOAT -> for (i in 0 until count) out[at + i] = b.getFloat(p + i * 4)
                C.ENCODING_PCM_24BIT -> for (i in 0 until count) {
                    val k = p + i * 3
                    out[at + i] = ((b.get(k).toInt() and 255) or (b.get(k + 1).toInt() and 255 shl 8) or (b.get(k + 2).toInt() shl 16)) / 8388608f
                }
                C.ENCODING_PCM_32BIT -> for (i in 0 until count) out[at + i] = b.getInt(p + i * 4) / 2147483648f
                C.ENCODING_PCM_8BIT -> for (i in 0 until count) out[at + i] = ((b.get(p + i).toInt() and 255) - 128) / 128f
                C.ENCODING_PCM_16BIT_BIG_ENDIAN -> for (i in 0 until count) out[at + i] = java.lang.Short.reverseBytes(b.getShort(p + i * 2)) / 32768f
                C.ENCODING_PCM_24BIT_BIG_ENDIAN -> for (i in 0 until count) {
                    val k = p + i * 3
                    out[at + i] = ((b.get(k + 2).toInt() and 255) or (b.get(k + 1).toInt() and 255 shl 8) or (b.get(k).toInt() shl 16)) / 8388608f
                }
                C.ENCODING_PCM_32BIT_BIG_ENDIAN -> for (i in 0 until count) out[at + i] = Integer.reverseBytes(b.getInt(p + i * 4)) / 2147483648f
                C.ENCODING_PCM_DOUBLE -> for (i in 0 until count) out[at + i] = b.getDouble(p + i * 8).toFloat()
                else -> error("Unsupported PCM encoding $encoding")
            }
        }
    }
}
