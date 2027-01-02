package app.lucy.audio

import app.lucy.core.dsp.DspParams
import app.lucy.core.dsp.SpectrumTap
import app.lucy.core.dsp.autoPreampDb
import app.lucy.core.dsp.loudnessShiftDb
import app.lucy.core.dsp.makeupDb
import app.lucy.core.dsp.replayGainDb
import app.lucy.core.GainMode
import app.lucy.core.ReplayGain
import app.lucy.core.Track
import app.lucy.data.Settings
import kotlinx.coroutines.flow.MutableStateFlow

data class SleepTimer(val endsAt: Long?, val endOfTrack: Boolean)

/** The meeting point between the interface, the playback service and the audio thread. One process, one bus. */
class AudioBus(private val find: (String) -> Track?) {
    @Volatile var params = DspParams()
        private set
    @Volatile private var gainMode = GainMode.TRACK
    val tap = SpectrumTap()
    /** How far the newest tapped sample is ahead of the speaker, in frames. */
    @Volatile var lagFrames = 0
    @Volatile var limiterDb = 0f
    /** Rate and depth the engine was last configured with. */
    val format = MutableStateFlow<Pair<Int, String>?>(null)
    val sleep = MutableStateFlow<SleepTimer?>(null)

    fun apply(s: Settings) {
        val eq = s.eq
        val preamp = if (s.autoPreamp) autoPreampDb(eq) else s.manualPreampDb
        val makeup = if (s.autoPreamp) makeupDb(eq, preamp, s.limiter) else 0f
        val boost = if (s.extraLoud) EXTRA_DB else 0f
        params = DspParams(eq, preamp + makeup + boost, s.tuned, (loudnessShiftDb(eq, preamp) + makeup).coerceAtMost(6f) + boost, s.limiter || s.extraLoud)
        gainMode = s.gainMode
    }

    /** Read once per track, so a loudness measured during playback never shifts the volume mid-song. */
    fun gainInfo(mediaId: String?): ReplayGain? = mediaId?.takeUnless { it.startsWith(CLIP) }?.let(find)?.replayGain
    fun gainDb(info: ReplayGain?) = replayGainDb(gainMode, info, params.limiter)

    companion object {
        const val CLIP = "clip:"
        private const val EXTRA_DB = 5f
    }
}
