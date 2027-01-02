package app.lucy.core.dsp

import app.lucy.core.EqPreset
import app.lucy.core.EqSettings
import app.lucy.core.GainMode
import app.lucy.core.ReplayGain
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

val BAND_HZ = floatArrayOf(31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)
const val BAND_Q = 1.41421356
const val BASS_HZ = 105.0
const val AIR_HZ = 10_000.0
const val EQ_RANGE_DB = 12f
const val MAX_POINTS = 6

enum class Shape { PEAKING, LOW_SHELF, HIGH_SHELF }

/** RBJ cookbook biquad, normalised so a0 = 1. Shelves use slope 1. */
class Coefficients(@JvmField val b0: Double, @JvmField val b1: Double, @JvmField val b2: Double, @JvmField val a1: Double, @JvmField val a2: Double) {

    fun magnitudeDb(hz: Double, sampleRate: Int): Double {
        val w = 2 * PI * hz / sampleRate
        val c1 = cos(w); val s1 = sin(w); val c2 = cos(2 * w); val s2 = sin(2 * w)
        val num = sq(b0 + b1 * c1 + b2 * c2) + sq(b1 * s1 + b2 * s2)
        val den = sq(1 + a1 * c1 + a2 * c2) + sq(a1 * s1 + a2 * s2)
        return 10 * log10(num / den)
    }

    companion object {
        val IDENTITY = Coefficients(1.0, 0.0, 0.0, 0.0, 0.0)

        fun design(shape: Shape, hz: Double, q: Double, gainDb: Double, sampleRate: Int): Coefficients {
            // A band above Nyquist has nothing to act on.
            if (abs(gainDb) < 1e-4 || hz >= sampleRate * 0.49) return IDENTITY
            val a = 10.0.pow(gainDb / 40)
            val w0 = 2 * PI * hz / sampleRate
            val cs = cos(w0)
            val sn = sin(w0)
            if (shape == Shape.PEAKING) {
                val alpha = sn / (2 * q)
                val a0 = 1 + alpha / a
                return Coefficients((1 + alpha * a) / a0, -2 * cs / a0, (1 - alpha * a) / a0, -2 * cs / a0, (1 - alpha / a) / a0)
            }
            val k = 2 * sqrt(a) * (sn / 2 * sqrt(2.0))
            val s = if (shape == Shape.LOW_SHELF) 1.0 else -1.0
            val a0 = (a + 1) + s * (a - 1) * cs + k
            return Coefficients(
                a * ((a + 1) - s * (a - 1) * cs + k) / a0,
                s * 2 * a * ((a - 1) - s * (a + 1) * cs) / a0,
                a * ((a + 1) - s * (a - 1) * cs - k) / a0,
                -s * 2 * ((a - 1) + s * (a + 1) * cs) / a0,
                ((a + 1) + s * (a - 1) * cs - k) / a0,
            )
        }

        private fun sq(x: Double) = x * x
    }
}

fun EqSettings.filters(sampleRate: Int): List<Coefficients> =
    bands.mapIndexed { i, db -> Coefficients.design(Shape.PEAKING, BAND_HZ[i].toDouble(), BAND_Q, db.toDouble(), sampleRate) } +
        Coefficients.design(Shape.LOW_SHELF, BASS_HZ, 1.0, bass.toDouble(), sampleRate) +
        Coefficients.design(Shape.HIGH_SHELF, AIR_HZ, 1.0, air.toDouble(), sampleRate) +
        points.take(MAX_POINTS).map { Coefficients.design(Shape.PEAKING, it.hz.toDouble(), it.q.toDouble(), it.gain.toDouble(), sampleRate) }

private val GRID = DoubleArray(160) { 20 * 1000.0.pow(it / 159.0) }

/** Combined response at log-spaced points from 20 Hz to 20 kHz. */
fun EqSettings.curve(points: Int, sampleRate: Int = 48_000): FloatArray {
    val f = filters(sampleRate)
    return FloatArray(points) { i ->
        val hz = 20 * 1000.0.pow(i / (points - 1.0))
        f.sumOf { if (it === Coefficients.IDENTITY) 0.0 else it.magnitudeDb(hz, sampleRate) }.toFloat()
    }
}

/** Headroom that keeps the tallest point of the curve at or below unity. */
fun autoPreampDb(eq: EqSettings, sampleRate: Int = 48_000): Float {
    val f = eq.filters(sampleRate)
    val peak = GRID.filter { it < sampleRate / 2 }.maxOf { hz -> f.sumOf { it.magnitudeDb(hz, sampleRate) } }
    return if (peak < 0.05) 0f else (-ceil(peak * 10) / 10).toFloat()
}

/**
 * How much quieter or louder typical music becomes through the curve and preamp. Weighs a
 * pink-ish spectrum by an approximation of BS.1770 K-weighting. Drives the matched A/B switch.
 */
fun loudnessShiftDb(eq: EqSettings, preampDb: Float, sampleRate: Int = 48_000): Float {
    val f = eq.filters(sampleRate)
    var before = 0.0
    var after = 0.0
    for (hz in GRID) {
        if (hz >= sampleRate / 2) continue
        val k = -10 * log10(1 + (38 / hz).pow(4)) + 4 / (1 + (1500 / hz).pow(2.4))
        val spectrum = if (hz > 2000) -10 * log10(hz / 2000) else 0.0
        val power = 10.0.pow((k + spectrum) / 10)
        before += power
        after += power * 10.0.pow(f.sumOf { it.magnitudeDb(hz, sampleRate) } / 10)
    }
    return (10 * log10(after / before) + preampDb).toFloat()
}

/** Perceptual volume: a 60 dB log range that still reaches silence at zero. */
fun volumeToGain(slider: Float): Float {
    val v = slider.coerceIn(0f, 1f)
    if (v == 0f) return 0f
    val gain = 10f.pow((v - 1) * 3)
    return if (v < 0.1f) gain * v / 0.1f else gain
}

fun dbToGain(db: Float): Float = 10f.pow(db / 20)
fun gainToDb(gain: Float): Float = if (gain <= 1e-6f) -120f else 20 * log10(gain)

/**
 * What the curve and its preamp take away from the loudness, to be given back. The limiter holds the few peaks that
 * then reach the top, and without a limiter nothing is given back.
 */
fun makeupDb(eq: EqSettings, preampDb: Float, limiter: Boolean): Float = if (limiter) (-loudnessShiftDb(eq, preampDb)).coerceIn(0f, 6f) else 0f

/** ReplayGain levels songs at -18 LUFS, 10 dB under what today's songs are made at and other players play. Headphones then run out of volume. */
private const val LOUDER_DB = 8f
/** How far quiet songs may be pushed into the limiter to reach that. */
private const val PUSH_DB = 3f

/** The change in level that makes songs equally loud, at about -10 LUFS. Lifts a song no further than its peaks and the limiter allow. */
fun replayGainDb(mode: GainMode, rg: ReplayGain?, limiter: Boolean = true): Float {
    if (mode == GainMode.OFF || rg == null) return 0f
    val gain = (if (mode == GainMode.ALBUM) rg.albumGain ?: rg.trackGain else rg.trackGain ?: rg.albumGain) ?: return 0f
    val room = max(0f, -20 * log10((rg.trackPeak ?: 1f).coerceIn(1e-3f, 1f))) + if (limiter) PUSH_DB else 0f
    return min(gain + LOUDER_DB, room).coerceIn(-24f, 12f)
}

object Presets {
    private fun p(id: String, name: String, bass: Float, air: Float, vararg b: Float) = EqPreset(id, name, EqSettings(b.toList(), bass, air))

    val ALL = listOf(
        EqPreset("flat", "Flat", EqSettings.FLAT),
        p("iem", "IEM reference", 2.5f, 1.5f, 1f, .5f, 0f, -1f, -.5f, 0f, .5f, -1f, -1.5f, 1f),
        p("warm", "Warm", 2f, 0f, 1f, 1.5f, 1.5f, 1f, .5f, 0f, -.5f, -1f, -1f, -.5f),
        p("sub", "Sub focus", 2f, 0f, 5f, 4f, 1.5f, -1f, -1f, 0f, 0f, 0f, 0f, 0f),
        p("vocal", "Vocal", -1f, 1f, -2f, -1.5f, -1f, 0f, 1f, 2.5f, 3f, 2f, .5f, 0f),
        p("bright", "Bright", 0f, 2f, 0f, 0f, 0f, -.5f, 0f, .5f, 1.5f, 2f, 2f, 2f),
        p("night", "Late night", -2f, 0f, -3f, -2f, -.5f, .5f, 1f, 1.5f, 1.5f, .5f, -1f, -2f),
        p("airpods", "AirPods Pro", 1f, 1.5f, 1f, .5f, -.5f, -1f, 0f, 0f, .5f, 1f, -.5f, 1f),
        p("sony", "Sony XM tamed", -1.5f, 1.5f, -1f, -2f, -2.5f, -1.5f, 0f, .5f, 1.5f, 2f, .5f, 1f),
        p("speaker", "Phone speaker", 0f, 1f, -6f, -4f, 2f, 2f, 0f, .5f, 1f, .5f, -1f, 0f),
    )

    val FLAT get() = ALL[0]
}
