@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.lucy.audio

import androidx.media3.common.C
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp3.Mp3Extractor
import app.lucy.core.tags.Mp3Index

/**
 * Media3 jumps within an MP3 by a table of 100 rounded points, or by assuming that every second takes the same
 * space, and takes the clock from that too. With a varying bitrate the clock can then be many seconds away
 * from the sound, and lyrics follow the clock. This replaces both the place to jump to and the time found there by counted ones.
 */
class ExactMp3Extractor(private val inner: Mp3Extractor, private val index: Mp3Index) : Extractor by inner {
    private var landed = C.TIME_UNSET
    private var shift = 0L

    override fun getUnderlyingImplementation(): Extractor = inner

    override fun init(output: ExtractorOutput) = inner.init(object : ExtractorOutput by output {
        override fun track(id: Int, type: Int): TrackOutput {
            val track = output.track(id, type)
            return object : TrackOutput by track {
                override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                    if (landed != C.TIME_UNSET) { shift = landed - timeUs; landed = C.TIME_UNSET }
                    track.sampleMetadata(timeUs + shift, flags, size, offset, cryptoData)
                }
            }
        }

        override fun seekMap(map: SeekMap) = output.seekMap(Exact(index.durationUs))
    })

    override fun seek(position: Long, timeUs: Long) {
        shift = 0
        landed = if (position == 0L) C.TIME_UNSET else index.timeAt(position)
        inner.seek(position, timeUs)
    }

    private inner class Exact(private val duration: Long) : SeekMap {
        override fun isSeekable() = true
        override fun getDurationUs() = duration
        override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints = index.before(timeUs).let { (time, position) -> SeekMap.SeekPoints(SeekPoint(time, position)) }
    }
}
