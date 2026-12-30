@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.lucy.audio

import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DecoderAudioRenderer
import app.lucy.core.dsp.AlacDecoder

/** Apple Lossless through Lucy's own decoder, because phones are not required to ship one. */
class AlacRenderer(handler: Handler?, listener: AudioRendererEventListener?, sink: AudioSink) :
    DecoderAudioRenderer<AlacRenderer.Adapter>(handler, listener, sink) {

    override fun getName() = "AlacRenderer"

    override fun supportsFormatInternal(format: Format): Int = when {
        format.sampleMimeType != MimeTypes.AUDIO_ALAC -> C.FORMAT_UNSUPPORTED_TYPE
        format.initializationData.isEmpty() -> C.FORMAT_UNSUPPORTED_SUBTYPE
        format.cryptoType != C.CRYPTO_TYPE_NONE -> C.FORMAT_UNSUPPORTED_DRM
        else -> C.FORMAT_HANDLED
    }

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?) = Adapter(format)

    override fun getOutputFormat(decoder: Adapter): Format = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setChannelCount(decoder.alac.channels)
        .setSampleRate(decoder.alac.sampleRate)
        .setPcmEncoding(encodingOf(decoder.alac))
        .build()

    class Failure(message: String, cause: Throwable) : DecoderException(message, cause)

    class Adapter(format: Format) :
        SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, Failure>(arrayOfNulls(8), arrayOfNulls(8)) {
        val alac = AlacDecoder(cookie(format.initializationData[0]))
        private var packet = ByteArray(0)
        private val pcm = ByteArray(alac.maxOutputSize)

        init {
            setInitialInputBufferSize(maxOf(format.maxInputSize, alac.maxOutputSize + 64))
        }

        override fun getName() = "lucy.alac"
        override fun createInputBuffer() = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)
        override fun createOutputBuffer() = SimpleDecoderOutputBuffer { releaseOutputBuffer(it) }
        override fun createUnexpectedDecodeException(error: Throwable) = Failure("ALAC decoding failed", error)

        override fun decode(inputBuffer: DecoderInputBuffer, outputBuffer: SimpleDecoderOutputBuffer, reset: Boolean): Failure? = try {
            val data = inputBuffer.data!!
            val n = data.remaining()
            if (packet.size < n) packet = ByteArray(n)
            data.get(packet, 0, n)
            val size = alac.decode(packet, n, pcm)
            outputBuffer.init(inputBuffer.timeUs, size).apply { put(pcm, 0, size); flip() }
            null
        } catch (e: RuntimeException) {
            Failure("Damaged ALAC packet", e)
        }
    }

    companion object {
        fun encodingOf(a: AlacDecoder) = when (a.outputBytes) { 2 -> C.ENCODING_PCM_16BIT; 3 -> C.ENCODING_PCM_24BIT; else -> C.ENCODING_PCM_32BIT }

        /** Extractors hand over either the bare 24-byte config or the whole atom around it. */
        fun cookie(data: ByteArray): ByteArray {
            val atom = String(data, 0, minOf(data.size, 16), Charsets.ISO_8859_1).indexOf("alac")
            return if (atom >= 0 && data.size >= atom + 8 + 24) data.copyOfRange(atom + 8, data.size) else data
        }
    }
}
