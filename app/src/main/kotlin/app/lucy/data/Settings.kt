package app.lucy.data

import app.lucy.core.DeviceProfile
import app.lucy.core.EqPreset
import app.lucy.core.EqSettings
import app.lucy.core.GainMode
import app.lucy.core.dsp.Presets
import kotlinx.serialization.Serializable

@Serializable
data class Settings(
    val profiles: List<DeviceProfile> = DEFAULT_PROFILES,
    val activeProfile: String = "iem",
    val followOutput: Boolean = true,
    val customPresets: List<EqPreset> = emptyList(),
    val tuned: Boolean = true,
    val autoPreamp: Boolean = true,
    val manualPreampDb: Float = 0f,
    val limiter: Boolean = true,
    val gainMode: GainMode = GainMode.TRACK,
    val volume: Float = 1f,
    val crossfadeSeconds: Int = 0,
    val gaplessAlbums: Boolean = true,
    /** Do not give up the speaker when a game or another app starts making sound. */
    val playOverOthers: Boolean = true,
    val lockScreenLyrics: Boolean = true,
    val youtubeKey: String = "",
    /** Add songs by themselves when they appear on the phone. */
    val autoAdd: Boolean = true,
    /** The question for the audio permission was waved away. */
    val autoAddAsked: Boolean = false,
    /** Look up covers on YouTube for files that have none. */
    val autoCovers: Boolean = true,
    /** Covers and lyrics both follow this one. */
    val coversOnMobile: Boolean = false,
    /** Discover shows only songs that can be saved for offline. */
    val onlyDownloads: Boolean = false,
    /** Fetch lyrics ahead of time for the songs on this phone. */
    val autoLyrics: Boolean = true,
    /** Take a song out when it is in the library twice. */
    val autoDuplicates: Boolean = true,
    /** Lyric corrections made before 1.9 were made up for a clock that was wrong after a jump. They are dropped once. */
    val exactClock: Boolean = false,
    /** Per track lyric nudge in milliseconds. */
    val nudges: Map<String, Int> = emptyMap(),
    /** Per clip: where in the song it starts, learned from tapping a line. */
    val clipStarts: Map<String, Double> = emptyMap(),
) {
    val profile get() = profiles.firstOrNull { it.id == activeProfile } ?: profiles[0]
    val presets get() = Presets.ALL + customPresets
    fun preset(id: String) = presets.firstOrNull { it.id == id } ?: Presets.FLAT
    /** The curve in use: the profile's own edits, or its preset. */
    val eq: EqSettings get() = profile.eq ?: preset(profile.presetId).eq

    fun withProfile(change: (DeviceProfile) -> DeviceProfile) = copy(profiles = profiles.map { if (it.id == profile.id) change(it) else it })
}

val DEFAULT_PROFILES = listOf(
    DeviceProfile("iem", "Wired IEMs", "Wired, no delay", "iem"),
    DeviceProfile("airpods", "AirPods Pro", "Bluetooth AAC", "airpods", latencyMs = 160),
    DeviceProfile("dac", "USB DAC", "Wired, no delay", "flat"),
    DeviceProfile("sony", "Sony WH-1000XM", "Bluetooth LDAC", "sony", latencyMs = 220),
    DeviceProfile("speaker", "Device Speaker", "Built in", "speaker"),
)

@Serializable
data class QueueState(val mediaIds: List<String> = emptyList(), val index: Int = 0)
