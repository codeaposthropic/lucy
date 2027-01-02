package app.lucy.core

import kotlinx.serialization.Serializable

/** Plain Kotlin only: nothing in this module may touch Android. */

@Serializable
enum class TrackKind { LOCAL, DEMO, REMOTE }

@Serializable
data class ReplayGain(
    val trackGain: Float? = null,
    val albumGain: Float? = null,
    /** Linear, 1.0 is full scale. */
    val trackPeak: Float? = null,
    /** True when Lucy measured the audio itself because the file had no tags. */
    val measured: Boolean = false,
)

@Serializable
data class Track(
    val id: String,
    val kind: TrackKind,
    val title: String,
    val artist: String,
    val album: String = "",
    val albumArtist: String? = null,
    val trackNo: Int? = null,
    val discNo: Int? = null,
    val year: Int? = null,
    val genre: String? = null,
    /** Seconds. */
    val duration: Double = 0.0,
    val codec: String = "",
    val lossless: Boolean = false,
    val sampleRate: Int? = null,
    val bitDepth: Int? = null,
    val bitrate: Int? = null,
    /** content:// or file:// address of the audio, for local and demo tracks. */
    val uri: String? = null,
    /** File name inside the app's cover folder. */
    val coverFile: String? = null,
    val coverUrl: String? = null,
    /** Which generation of the cover search has dealt with this song. 0 is none; see CoverFinder. */
    val coverSearch: Int = 0,
    /** The cover the file came with, kept so it can be put back. */
    val ownCover: String? = null,
    /** The user typed or swapped the names, so the search leaves them alone. */
    val namesByHand: Boolean = false,
    /** 30 second clip of a catalogue track. */
    val previewUrl: String? = null,
    /** Full song from the free catalogue. */
    val streamUrl: String? = null,
    /** The artist allows offline copies of [streamUrl]. */
    val downloadable: Boolean = false,
    val pageUrl: String? = null,
    val fileName: String? = null,
    val fileSize: Long? = null,
    val addedAt: Long = 0,
    val liked: Boolean = false,
    val replayGain: ReplayGain? = null,
    /** Waveform overview: two hex digits per bucket. */
    val peaks: String? = null,
    val hasLyrics: Boolean = false,
    /** Which generation of the lyrics search has dealt with this song; see LyricsFinder. */
    val lyricSearch: Int = 0,
    /** Folder the file is in, like "Music/Old". Null when nobody looked yet, empty when it is unknown. */
    val folder: String? = null,
    /** Tempo in beats per minute, and when the first beat falls in seconds. 0 means there is no steady beat. */
    val bpm: Float? = null,
    val beat: Float = 0f,
    /** How the song sounds, from listening to it; see soundOf. Null until Lucy has listened. */
    val sound: List<Int>? = null,
    /** What its words are about; see themeOf. */
    val theme: List<Int>? = null,
    /** Seconds the words are sung later than its lyrics say, from listening to the file. */
    val lyricShift: Float = 0f,
    /** The voice was clear enough to be certain of [lyricShift]. */
    val shiftHeard: Boolean = false,
    /** Which times of the lyrics [lyricShift] was worked out for. Null when it was not tried. */
    val shiftFor: Int? = null,
)

@Serializable
data class Playlist(val id: String, val name: String, val trackIds: List<String>, val createdAt: Long)

@Serializable
data class LyricLine(val time: Double, val text: String)

@Serializable
data class Lyrics(val synced: Boolean, val lines: List<LyricLine>, val source: String, val duration: Double? = null)

@Serializable
data class EqPoint(val hz: Float, val gain: Float, val q: Float = 1f)

@Serializable
data class EqSettings(val bands: List<Float>, val bass: Float = 0f, val air: Float = 0f, /** Free filters on top of the ten bands. */ val points: List<EqPoint> = emptyList()) {
    companion object {
        val FLAT = EqSettings(List(10) { 0f })
    }
}

@Serializable
data class EqPreset(val id: String, val name: String, val eq: EqSettings, val custom: Boolean = false)

@Serializable
enum class GainMode { OFF, TRACK, ALBUM }

@Serializable
data class DeviceProfile(
    val id: String,
    val name: String,
    val hint: String,
    val presetId: String,
    /** Null while the profile uses its preset untouched. */
    val eq: EqSettings? = null,
    val latencyMs: Int = 0,
    /** Name of the headphones this profile was made for. It is used by itself when they connect. */
    val device: String? = null,
)

/** True when the whole song can play through Lucy's own engine, in the background and with the EQ. */
val Track.isFull get() = uri != null || streamUrl != null || kind == TrackKind.DEMO

/** A song from a restored backup whose file has not turned up on this phone. */
val Track.isMissing get() = kind == TrackKind.LOCAL && uri == null

data class VideoCandidate(val videoId: String, val title: String, val channel: String, val duration: Int,
    /** Square album art, for songs from YouTube Music. */
    val art: String? = null,
    val album: String = "",
)
