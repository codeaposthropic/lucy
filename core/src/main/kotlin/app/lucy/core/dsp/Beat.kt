package app.lucy.core.dsp

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/** Finds the tempo of a song while it is decoded, and where its beats fall. */
class BeatTracker(private val sampleRate: Int, private val channels: Int) {
    // Two bands: the kick below 150 Hz, and everything. The difference from one 10 ms frame to the next marks a beat.
    private val hop = sampleRate / RATE
    /** Frames per second as they really are, since a hop is a whole number of samples. */
    private val rate = sampleRate.toDouble() / hop
    private val k = (1 - kotlin.math.exp(-2 * Math.PI * 150 / sampleRate)).toFloat()
    private var low1 = 0f
    private var low2 = 0f
    private var lowEnergy = 0.0
    private var energy = 0.0
    private var filled = 0
    private var lastLow = 0.0
    private var lastAll = 0.0
    private var onset = FloatArray(RATE * 240)
    private var n = 0

    fun add(data: FloatArray, count: Int) {
        for (i in 0 until count) {
            var x = 0f
            for (c in 0 until channels) x += data[i * channels + c]
            x /= channels
            low1 += (x - low1) * k
            low2 += (low1 - low2) * k
            lowEnergy += low2 * low2
            energy += x * x
            if (++filled == hop) {
                val a = ln(1 + 1000 * lowEnergy / hop); val b = ln(1 + 1000 * energy / hop)
                if (n == onset.size) onset = onset.copyOf(n * 2)
                onset[n++] = (max(0.0, a - lastLow) * 1.5 + max(0.0, b - lastAll)).toFloat()
                lastLow = a; lastAll = b
                lowEnergy = 0.0; energy = 0.0; filled = 0
            }
        }
    }

    class Beat(val bpm: Float, /** Seconds. */ val first: Float)

    /** Null without a steady beat, as in slow, free or spoken music. */
    fun beat(): Beat? {
        if (n < RATE * 20) return null
        // Take the local average away, so that loud parts do not count more.
        val flat = FloatArray(n)
        var sum = 0.0
        for (i in 0 until n) { sum += onset[i]; if (i >= RATE) sum -= onset[i - RATE]; flat[i] = max(0.0, onset[i] - sum / minOf(i + 1, RATE)).toFloat() }
        val power = (0 until n).sumOf { flat[it].toDouble() * flat[it] }
        // Beats are few and strong. A held note flutters a little all the time, and that repeats perfectly too.
        val mean = flat.sum() / n
        if (power / n < 0.0025 || power / n < 3 * mean * mean) return null
        fun match(lag: Int): Double { if (lag >= n) return 0.0; var s = 0.0; for (i in lag until n) s += flat[i] * flat[i - lag].toDouble(); return s / power }
        // Several beats at once make the match sharper than one beat does.
        val at = DoubleArray(RATE * 60 / SLOWEST * 4 + 8) { if (it < RATE / 5) 0.0 else match(it) }
        fun near(lag: Double): Double { val r = lag.roundToInt(); return maxOf(at.getOrElse(r - 1) { 0.0 }, at.getOrElse(r) { 0.0 }, at.getOrElse(r + 1) { 0.0 }) }
        var best = 0.0
        var bpm = 0.0
        var b = SLOWEST.toDouble()
        while (b <= FASTEST) {
            val lag = RATE * 60 / b
            val likely = 2.0.pow(-((ln(b / 115) / ln(2.0)) / 0.9).pow(2))
            val score = (near(lag) + near(lag * 2) * 0.8 + near(lag * 4) * 0.6) * likely
            if (score > best) { best = score; bpm = b }
            b += 0.5
        }
        if (bpm == 0.0 || near(RATE * 60 / bpm) < STEADY) return null
        // Then tune tempo and phase together over the whole song: a tenth of a beat per minute is audible after a few minutes.
        var top = -1.0
        var tempo = bpm
        var phase = 0.0
        var t = bpm - 1.5
        while (t <= bpm + 1.5) {
            val period = rate * 60 / t
            val bins = DoubleArray(period.roundToInt())
            for (i in 0 until n) if (flat[i] > 0) bins[((i % period) / period * bins.size).toInt().coerceAtMost(bins.lastIndex)] += flat[i].toDouble()
            for (p in bins.indices) {
                val s = bins[p] + 0.5 * (bins[(p + 1) % bins.size] + bins[(p + bins.size - 1) % bins.size])
                if (s > top) { top = s; tempo = t; phase = (p + 0.5) / bins.size * period }
            }
            t += 0.05
        }
        return Beat(((tempo * 20).roundToInt() / 20f), (phase / rate).toFloat())
    }

    private companion object {
        const val RATE = 100
        const val SLOWEST = 65
        const val FASTEST = 185
        const val STEADY = 0.12
    }
}

/** How to join two songs on the beat. */
class BeatMatch(
    /** Speed for the new song while both play. */
    val speed: Float,
    /** The new song's first beat, in seconds. It starts there. */
    val first: Double,
    /** Seconds until the old song's next beat, where the new one should start. */
    val untilBeat: Double,
    private val oldBpm: Float, private val oldBeat: Float, private val newBpm: Float,
) {
    val newBeatSeconds get() = 60.0 / newBpm

    /** How many of its own beats the new song is behind, between -0.5 and 0.5. */
    fun beatsApart(old: Double, new: Double): Double {
        // Counted in the slower of the two when one runs at half the other's tempo.
        val ratio = newBpm * speed / oldBpm
        val a = (old - oldBeat) * oldBpm / 60 * ratio
        val b = (new - first) * newBpm / 60
        val d = (a - b) % 1.0
        return if (d > 0.5) d - 1 else if (d < -0.5) d + 1 else d
    }
}

/** Null when the tempos are too far apart to be bent together unheard, or one song has no steady beat. */
fun beatMatch(oldBpm: Float?, oldBeat: Float, position: Double, newBpm: Float?, newBeat: Float): BeatMatch? {
    if (oldBpm == null || newBpm == null || oldBpm <= 0 || newBpm <= 0) return null
    // Half and double time fit as well.
    val speed = listOf(1f, 2f, 0.5f).map { oldBpm / newBpm * it }.minBy { abs(it - 1) }
    if (abs(speed - 1) > 0.08f) return null
    val period = 60.0 / oldBpm
    return BeatMatch(speed, newBeat.toDouble(), ((oldBeat - position) % period + period) % period, oldBpm, oldBeat, newBpm)
}
