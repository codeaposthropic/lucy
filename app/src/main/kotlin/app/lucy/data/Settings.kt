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
    /** A few dB more, held by the limiter. */
    val extraLoud: Boolean = false,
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
    /** Discover shows only songs that play on with the screen off. */
    val onlyBackground: Boolean = false,
    /** Fetch lyrics ahead of time for the songs on this phone. */
    val autoLyrics: Boolean = true,
    /** Take a song out when it is in the library twice. */
    val autoDuplicates: Boolean = true,
    /** Lyric corrections made before 1.9 were made up for a clock that was wrong after a jump. They are dropped once. */
    val exactClock: Boolean = false,
    /** Language to show under the lyrics: "en", "hi", "ne", or empty. */
    val translateTo: String = "",
    /** Hindi and Nepali lyrics in English letters. */
    val latinLyrics: Boolean = false,
    /** Go on with similar songs when the queue ends. */
    val autoplay: Boolean = true,
    val speed: Float = 1f,
    /** The floating YouTube window is at its larger size. */
    val largeVideo: Boolean = false,
    /** In semitones. */
    val pitch: Float = 0f,
    /** Join songs on the beat during a crossfade. */
    val beatMatch: Boolean = false,
    val look: Look = Look.DARK,
    /** A fixed colour, or null to take it from the cover. */
    val color: Int? = null,
    val lastBackup: Long = 0,
    /** Per track lyric nudge in milliseconds. */
    /** Listen to the songs on the phone, to line up lyrics and to fill the albums by mood. */
    val listen: Boolean = true,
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
enum class Look(val label: String) { DARK("Dark"), LIGHT("Light"), SYSTEM("Like the phone") }

@Serializable
data class QueueState(val mediaIds: List<String> = emptyList(), val index: Int = 0)

/** A queue that made way for another one, with the place in it. */
@Serializable
data class SavedQueue(val id: String, val mediaIds: List<String>, val index: Int, /** Seconds. */ val position: Double, val at: Long, /** Never dropped to make room. */ val kept: Boolean = false)

@Serializable
data class SavedQueues(val list: List<SavedQueue> = emptyList()) {
    /** The same songs again replace their older entry. Only the newest few that nobody chose to keep stay. */
    fun with(q: SavedQueue): SavedQueues {
        val same = list.firstOrNull { it.mediaIds.toSet() == q.mediaIds.toSet() }
        val all = listOf(q.copy(kept = q.kept || same?.kept == true)) + list.filter { it !== same }
        val loose = all.filter { !it.kept }.take(MAX).mapTo(HashSet()) { it.id }
        return SavedQueues(all.filter { it.kept || it.id in loose })
    }
    companion object { private const val MAX = 12 }
}
