package app.lucy.core.dsp

import app.lucy.core.EqSettings
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Everything the audio thread needs. Swapped as a whole, so it can be published through a volatile. */
data class DspParams(
    val eq: EqSettings = EqSettings.FLAT,
    val preampDb: Float = 0f,
    /** False plays the untouched signal at the loudness of the tuned one. */
    val tuned: Boolean = true,
    val rawMatchDb: Float = 0f,
    val limiter: Boolean = true,
)

/**
 * The single signal path:
 * ReplayGain -> (preamp -> 10 bands -> bass shelf -> air shelf -> free filters | matched raw) -> true-peak limiter.
 *
 * Works on interleaved float frames and allocates nothing while running. Output is delayed by
 * [latencyFrames], which the caller hides by dropping that many frames up front and calling [drain].
 */
class DspChain(val sampleRate: Int, val channels: Int) {
    private val gains = FloatArray(FILTERS)
    private val coefficients = Array(FILTERS) { Coefficients.IDENTITY }
    private val z1 = Array(FILTERS) { DoubleArray(channels) }
    private val z2 = Array(FILTERS) { DoubleArray(channels) }
    private val hz = FloatArray(MAX_POINTS)
    private val q = FloatArray(MAX_POINTS) { 1f }
    private var preamp = 1f
    private var raw = 1f
    private var mix = 1f
    private var replayGain = 1f
    private var primed = false
    private val limiter = Limiter(sampleRate, channels)

    val latencyFrames get() = limiter.latencyFrames
    /** Most recent limiter action in dB, zero or negative. */
    val reductionDb get() = gainToDb(limiter.lastGain)

    fun reset() {
        z1.forEach { it.fill(0.0) }
        z2.forEach { it.fill(0.0) }
        limiter.reset()
        primed = false
    }

    fun process(data: FloatArray, frames: Int, params: DspParams, replayGainDb: Float) {
        var start = 0
        while (start < frames) {
            val n = min(BLOCK, frames - start)
            block(data, start, n, params, dbToGain(replayGainDb))
            start += n
        }
        limiter.process(data, frames, params.limiter)
    }

    /** Pushes the last [latencyFrames] frames out after the end of a stream. */
    fun drain(params: DspParams): FloatArray {
        val out = FloatArray(latencyFrames * channels)
        limiter.process(out, latencyFrames, params.limiter)
        return out
    }

    private fun block(data: FloatArray, start: Int, n: Int, p: DspParams, rgTarget: Float) {
        // Parameters glide over a few blocks (about 20 ms) so that no control ever clicks.
        val step = if (primed) min(1f, n / (sampleRate * GLIDE_SECONDS)) else 1f
        for (i in 0 until FILTERS) {
            val point = if (i < 12) null else p.eq.points.getOrNull(i - 12)
            val target = if (i < 10) p.eq.bands[i] else if (i == 10) p.eq.bass else if (i == 11) p.eq.air else point?.gain ?: 0f
            val moved = point != null && (point.hz != hz[i - 12] || point.q != q[i - 12])
            if (moved) { hz[i - 12] = point!!.hz; q[i - 12] = point.q }
            if (gains[i] == target && primed && !moved) continue
            val next = gains[i] + (target - gains[i]) * step
            gains[i] = if (abs(target - next) < 0.01f) target else next
            coefficients[i] = design(i, gains[i])
        }
        val preamp0 = preamp; val raw0 = raw; val mix0 = mix; val rg0 = replayGain
        preamp += (dbToGain(p.preampDb) - preamp) * step
        raw += (dbToGain(p.rawMatchDb) - raw) * step
        mix += ((if (p.tuned) 1f else 0f) - mix) * step
        if (abs(mix - (if (p.tuned) 1f else 0f)) < 0.0005f) mix = if (p.tuned) 1f else 0f
        replayGain += (rgTarget - replayGain) * step
        val from = if (primed) 0f else 1f
        primed = true

        for (c in 0 until channels) {
            var i = start * channels + c
            for (k in 0 until n) {
                val t = max(from, (k + 1f) / n)
                val x = data[i] * (rg0 + (replayGain - rg0) * t)
                var y = (x * (preamp0 + (preamp - preamp0) * t)).toDouble()
                for (f in 0 until FILTERS) {
                    val q = coefficients[f]
                    if (q === Coefficients.IDENTITY) continue
                    val out = q.b0 * y + z1[f][c]
                    z1[f][c] = q.b1 * y - q.a1 * out + z2[f][c]
                    z2[f][c] = q.b2 * y - q.a2 * out
                    y = out
                }
                val m = mix0 + (mix - mix0) * t
                data[i] = (y * m).toFloat() + x * (raw0 + (raw - raw0) * t) * (1 - m)
                i += channels
            }
        }
        for (f in 0 until FILTERS) for (c in 0 until channels) {
            if (abs(z1[f][c]) < 1e-18) z1[f][c] = 0.0
            if (abs(z2[f][c]) < 1e-18) z2[f][c] = 0.0
        }
    }

    private fun design(i: Int, db: Float) = when (i) {
        10 -> Coefficients.design(Shape.LOW_SHELF, BASS_HZ, 1.0, db.toDouble(), sampleRate)
        11 -> Coefficients.design(Shape.HIGH_SHELF, AIR_HZ, 1.0, db.toDouble(), sampleRate)
        in 12 until FILTERS -> Coefficients.design(Shape.PEAKING, hz[i - 12].toDouble(), q[i - 12].toDouble(), db.toDouble(), sampleRate)
        else -> Coefficients.design(Shape.PEAKING, BAND_HZ[i].toDouble(), BAND_Q, db.toDouble(), sampleRate)
    }

    private companion object {
        const val BLOCK = 64
        const val FILTERS = 12 + MAX_POINTS
        const val GLIDE_SECONDS = 0.008f
    }
}

/**
 * Look-ahead limiter that watches 4x oversampled (true) peaks.
 * A sliding minimum followed by an equally long average reaches full reduction exactly when the
 * peak arrives, so the ceiling holds without clipping the attack.
 */
class Limiter(sampleRate: Int, private val channels: Int, ceilingDb: Float = -1f) {
    private val ceiling = dbToGain(ceilingDb)
    private val window = max(16, sampleRate * 3 / 2000)
    val latencyFrames = window - 1 + HALF_TAPS
    private val release = 1 - exp(-1f / (sampleRate * 0.09f))

    private val delay = FloatArray(latencyFrames * channels)
    private var delayAt = 0
    private val history = Array(channels) { FloatArray(TAPS) }
    private var historyAt = 0
    private val needed = FloatArray(window) { 1f }
    private val held = FloatArray(window) { 1f }
    private var windowAt = 0
    private var heldSum = window.toDouble()
    private var smooth = 1f

    @Volatile var lastGain = 1f
        private set

    fun reset() {
        delay.fill(0f); delayAt = 0
        history.forEach { it.fill(0f) }; historyAt = 0
        needed.fill(1f); held.fill(1f); windowAt = 0
        heldSum = window.toDouble()
        smooth = 1f; lastGain = 1f
    }

    fun process(data: FloatArray, frames: Int, enabled: Boolean) {
        var lowest = 1f
        for (n in 0 until frames) {
            var peak = 0f
            for (c in 0 until channels) {
                val h = history[c]
                h[historyAt] = data[n * channels + c]
                peak = max(peak, truePeak(h))
            }
            historyAt = (historyAt + 1) % TAPS

            needed[windowAt] = if (enabled && peak > ceiling) ceiling / peak else 1f
            var floor = 1f
            for (v in needed) if (v < floor) floor = v
            smooth = if (floor < smooth) floor else min(floor, smooth + (1 - smooth) * release)
            heldSum += smooth - held[windowAt]
            held[windowAt] = smooth
            windowAt = (windowAt + 1) % window
            if (windowAt == 0) heldSum = held.sumOf { it.toDouble() }
            val gain = min(1f, (heldSum / window).toFloat())
            if (gain < lowest) lowest = gain

            for (c in 0 until channels) {
                val i = n * channels + c
                val out = delay[delayAt + c] * gain
                delay[delayAt + c] = data[i]
                data[i] = out.coerceIn(-1f, 1f)
            }
            delayAt = (delayAt + channels) % delay.size
        }
        lastGain = lowest
    }

    private fun truePeak(h: FloatArray): Float {
        // The sample itself, plus three interpolated points before the next one.
        var peak = abs(h[(historyAt + TAPS - HALF_TAPS + 1) % TAPS])
        // Quiet passages cannot exceed the ceiling between samples; skip the filter for them.
        var loudest = 0f
        for (v in h) { val a = abs(v); if (a > loudest) loudest = a }
        if (loudest < ceiling * 0.4f) return loudest
        for (phase in PHASES) {
            var sum = 0f
            for (t in 0 until TAPS) sum += h[(historyAt + 1 + t) % TAPS] * phase[t]
            peak = max(peak, abs(sum))
        }
        return peak
    }

    private companion object {
        const val TAPS = 12
        const val HALF_TAPS = 6
        val PHASES = Array(3) { p ->
            val shift = (p + 1) / 4.0
            val taps = DoubleArray(TAPS) { t ->
                val x = t - (HALF_TAPS - 1) - shift
                val sinc = if (abs(x) < 1e-9) 1.0 else sin(PI * x) / (PI * x)
                sinc * (0.5 + 0.5 * cos(PI * x / HALF_TAPS))
            }
            val sum = taps.sum()
            FloatArray(TAPS) { (taps[it] / sum).toFloat() }
        }
    }
}
