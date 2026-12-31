@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.lucy.audio

import android.content.Context
import android.net.Uri
import android.os.Handler
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mp3.Mp3Extractor
import app.lucy.core.Track
import app.lucy.core.tags.TagReader
import app.lucy.data.Library

val LUCY_AUDIO: AudioAttributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()

class LucyRenderers(context: Context, private val bus: AudioBus) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink =
        LucyAudioSink(DefaultAudioSink.Builder(context).setEnableFloatOutput(true).build(), bus)

    override fun buildAudioRenderers(
        context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector, enableDecoderFallback: Boolean,
        audioSink: AudioSink, eventHandler: Handler, eventListener: AudioRendererEventListener, out: ArrayList<Renderer>,
    ) {
        out += AlacRenderer(eventHandler, eventListener, audioSink)
        super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener, out)
    }
}

fun buildPlayer(context: Context, bus: AudioBus): ExoPlayer {
    val extractors = object : ExtractorsFactory {
        override fun createExtractors() = extractors(0)
        override fun createExtractors(uri: Uri, headers: Map<String, List<String>>): Array<Extractor> {
            // The seek table of such an MP3 can be seconds off, and then the clock and the lyrics are too. Counting frames is exact, but means reading the file up to there.
            val local = uri.scheme == "content" || uri.scheme == "file"
            val exact = local && runCatching { FileSource(context, uri).use(TagReader::isVariableMp3) }.getOrDefault(false)
            return extractors(if (exact) Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING else 0)
        }
        private fun extractors(mp3: Int): Array<Extractor> =
            arrayOf(AiffExtractor(), *DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true).setMp3ExtractorFlags(mp3).createExtractors())
    }
    val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true).setUserAgent("Lucy/1.0")
    return ExoPlayer.Builder(context, LucyRenderers(context, bus))
        .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(context, http), extractors))
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .setAudioAttributes(LUCY_AUDIO, false)
        .build()
        .apply { repeatMode = Player.REPEAT_MODE_OFF }
}

/** Media ids carry the source: "<track>" plays the song, "clip:<track>" its 30 second preview. */
fun mediaItem(library: Library, track: Track, clip: Boolean): MediaItem? {
    val uri = library.source(track, clip) ?: return null
    return MediaItem.Builder()
        .setMediaId(if (clip) AudioBus.CLIP + track.id else track.id)
        .setUri(uri)
        .setMediaMetadata(metadata(library, track, clip))
        .build()
}

fun metadata(library: Library, track: Track, clip: Boolean): MediaMetadata = MediaMetadata.Builder()
    .setTitle(track.title)
    .setArtist(if (clip) "${track.artist} · 30s clip" else track.artist)
    .setAlbumTitle(track.album)
    .setArtworkUri(library.artworkUri(track))
    .setIsPlayable(true).setIsBrowsable(false)
    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
    .build()
