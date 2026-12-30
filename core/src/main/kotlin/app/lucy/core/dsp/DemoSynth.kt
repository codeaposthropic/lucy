package app.lucy.core.dsp

import app.lucy.core.Lyrics
import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.core.parseLrc
import java.io.OutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/** Three original pieces rendered on the device, so there is something to play before any import. */
object DemoSynth {
    const val RATE = 48_000
    const val ALBUM = "Studio Tones"

    class Song(
        val id: String, val title: String, val bpm: Double, val hue: Int,
        /** One chord per bar, as MIDI notes; the first note is the root. */
        val chords: List<List<Int>>,
        val melody: List<Int?>, val drums: Boolean, val brightness: Double, val lrc: String,
    )

    private val SONGS = listOf(
        Song(
            "demo1", "Low Tide", 84.0, 196,
            listOf(listOf(45, 60, 64, 67), listOf(41, 57, 60, 64), listOf(48, 55, 64, 67), listOf(43, 59, 62, 69)),
            listOf(76, null, 72, null, 71, 72, null, 67, null, 69, null, null, 72, null, 71, null), true, 0.5,
            "[00:02.86]The harbour hums a note below\n[00:08.57]Every rope is keeping time\n[00:14.29]Hold the low end, let it go\n[00:20.00]Tide comes in along the line\n[00:25.71]Quiet water, heavy sound\n[00:31.43]Nothing louder than the ground\n[00:37.14]Hold the low end, let it go\n[00:42.86]Let it go",
        ),
        Song(
            "demo2", "Glass Relay", 112.0, 268,
            listOf(listOf(38, 57, 62, 65), listOf(46, 58, 62, 65), listOf(41, 57, 60, 65), listOf(48, 55, 60, 64)),
            listOf(74, 77, 81, 77, 74, null, 72, 74, 69, null, 72, 74, 77, null, 76, 72), true, 0.9,
            "[00:02.14]Signal passes hand to hand\n[00:06.43]Clear as anything you've heard\n[00:10.71]Every pane of glass can sing\n[00:15.00]If you tap it with a word\n[00:19.29]Pass it on, pass it on\n[00:23.57]Bright until the light is gone\n[00:27.86]Pass it on, pass it on\n[00:32.14]Signal carried until dawn\n[00:38.57]Pass it on",
        ),
        Song(
            "demo3", "Night Bus Home", 72.0, 24,
            listOf(listOf(40, 55, 59, 62), listOf(45, 57, 60, 64), listOf(38, 54, 57, 62), listOf(43, 55, 59, 66)),
            listOf(71, null, null, 74, null, null, 69, null, 67, null, null, 66, null, null, 64, null), false, 0.35,
            "[00:03.33]Window seat and nobody near\n[00:10.00]Streetlights counting down the road\n[00:16.67]One more song before I'm here\n[00:23.33]One more song before I'm home\n[00:30.00]Rain is writing on the pane\n[00:36.67]Play the quiet one again\n[00:43.33]Home",
        ),
    )

    const val SECONDS = 48

    fun tracks(): List<Track> = SONGS.mapIndexed { i, s ->
        Track(
            id = s.id, kind = TrackKind.DEMO, title = s.title, artist = "Lucy", album = ALBUM, trackNo = i + 1,
            genre = "Demo", duration = SECONDS.toDouble(), codec = "WAV", lossless = true, sampleRate = RATE, bitDepth = 24, hasLyrics = true,
        )
    }

    fun hue(id: String) = SONGS.first { it.id == id }.hue
    fun lyrics(id: String): Lyrics? = SONGS.firstOrNull { it.id == id }?.let { parseLrc(it.lrc, "Demo", SECONDS.toDouble()) }

    fun render(id: String): FloatArray {
        val song = SONGS.first { it.id == id }
        val frames = SECONDS * RATE
        val out = FloatArray(frames * 2)
        val beat = 60 / song.bpm
        val bar = beat * 4
        val random = Random(song.hue)
        val bars = (SECONDS / bar).toInt()

        fun note(start: Double, length: Double, midi: Int, gain: Double, pan: Double, partials: Int, attack: Double, decay: Double) {
            val hz = 440 * 2.0.pow((midi - 69) / 12.0)
            val from = (start * RATE).toInt()
            val to = min(frames, ((start + length) * RATE).toInt())
            val left = gain * min(1.0, 1 - pan)
            val right = gain * min(1.0, 1 + pan)
            for (p in 1..partials) {
                val f = hz * p * (1 + (p - 1) * 0.0004)
                if (f > 18_000) break
                val amp = song.brightness.pow(p - 1.0) / p
                // Rotating phasor: far cheaper than a sine per sample.
                val w = 2 * PI * f / RATE
                val k = 2 * kotlin.math.cos(w)
                var a = sin(-w + p * 0.3); var b = sin(p * 0.3)
                for (i in from until to) {
                    val t = (i - from).toDouble() / RATE
                    val env = min(1.0, t / attack) * exp(-t * decay * (1 + p * 0.25)) * min(1.0, (to - i) / (0.02 * RATE))
                    val v = b * amp * env
                    out[i * 2] += (v * left).toFloat()
                    out[i * 2 + 1] += (v * right).toFloat()
                    val next = k * b - a; a = b; b = next
                }
            }
        }

        for (n in 0 until bars) {
            val chord = song.chords[n % song.chords.size]
            val at = n * bar
            for ((i, m) in chord.drop(1).withIndex()) note(at, bar + 0.3, m, 0.075, (i - 1) * 0.5, 5, 0.35, 0.25)
            for (hit in if (song.drums) listOf(0.0, 1.5, 2.5) else listOf(0.0, 2.0)) note(at + hit * beat, beat * 1.4, chord[0] - 12, 0.30, 0.0, 3, 0.012, 1.6)
            if (n > 0) for (s in 0 until 8) song.melody[(n % 2) * 8 + s]?.let { note(at + s * beat / 2, beat * 1.8, it, 0.11, if (s % 2 == 0) -0.35 else 0.35, 7, 0.004, 3.2) }
            if (song.drums && n > 0) for (q in 0 until 8) {
                val hit = at + q * beat / 2
                if (q % 4 == 0) drum(out, hit, 0.18) { t -> sin(2 * PI * (48 * t + 9 * (1 - exp(-t * 28)))) * exp(-t * 14) * 0.5 }
                if (q % 4 == 2) drum(out, hit, 0.14) { t -> ((random.nextDouble() * 2 - 1) * 0.6 + sin(2 * PI * 185 * t) * 0.4) * exp(-t * 26) * 0.2 }
                var last = 0.0
                drum(out, hit, 0.05) { t -> val x = random.nextDouble() * 2 - 1; val y = x - last; last = x; y * exp(-t * 95) * 0.05 }
            }
        }
        var peak = 0f
        for (v in out) peak = max(peak, abs(v))
        val gain = 0.8f / peak
        for (i in 0 until frames) {
            val edge = min(1f, min(i / 480f, (frames - i) / (RATE * 1.5f)))
            out[i * 2] *= gain * edge
            out[i * 2 + 1] *= gain * edge
        }
        return out
    }

    private inline fun drum(out: FloatArray, start: Double, length: Double, voice: (Double) -> Double) {
        val from = (start * RATE).toInt()
        for (i in from until min(out.size / 2, from + (length * RATE).toInt())) {
            val v = voice((i - from).toDouble() / RATE).toFloat()
            out[i * 2] += v
            out[i * 2 + 1] += v
        }
    }

    /** 24-bit stereo WAV. */
    fun writeWav(samples: FloatArray, out: OutputStream) {
        val bytes = samples.size * 3
        val h = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(2)
            .putInt(RATE).putInt(RATE * 6).putShort(6).putShort(24).put("data".toByteArray()).putInt(bytes)
        out.write(h.array())
        val b = ByteArray(3 * 8192)
        var i = 0
        while (i < samples.size) {
            val n = min(8192, samples.size - i)
            for (k in 0 until n) {
                val v = (samples[i + k].coerceIn(-1f, 1f) * 8_388_607).toInt()
                b[k * 3] = v.toByte(); b[k * 3 + 1] = (v shr 8).toByte(); b[k * 3 + 2] = (v shr 16).toByte()
            }
            out.write(b, 0, n * 3)
            i += n
        }
    }
}
