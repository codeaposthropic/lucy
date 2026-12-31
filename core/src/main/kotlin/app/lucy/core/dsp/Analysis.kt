package app.lucy.core.dsp

import app.lucy.core.ReplayGain
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Last few seconds of output, written by the audio thread and read by the spectrum view. */
class SpectrumTap {
    private val ring = FloatArray(SIZE)
    @Volatile private var written = 0L
    @Volatile var sampleRate = 48_000

    fun write(data: FloatArray, frames: Int, channels: Int) {
        var w = written
        for (n in 0 until frames) {
            var sum = 0f
            for (c in 0 until channels) sum += data[n * channels + c]
            ring[(w++ and MASK).toInt()] = sum / channels
        }
        written = w
    }

    /** Copies the [out].size samples that were written [lagFrames] ago. */
    fun read(out: FloatArray, lagFrames: Int) {
        val end = written - lagFrames.coerceIn(0, SIZE - out.size - 8192)
        for (i in out.indices) {
            val at = end - out.size + i
            out[i] = if (at < 0) 0f else ring[(at and MASK).toInt()]
        }
    }

    private companion object {
        const val SIZE = 1 shl 18
        const val MASK = (SIZE - 1).toLong()
    }
}

/** Radix-2 FFT folded into log-spaced bars, in dB. */
class SpectrumAnalyzer(private val size: Int = 4096) {
    private val re = FloatArray(size)
    private val im = FloatArray(size)
    private val window = FloatArray(size) { (0.5 - 0.5 * cos(2 * PI * it / (size - 1))).toFloat() }
    private val cosT = FloatArray(size / 2) { cos(2 * PI * it / size).toFloat() }
    private val sinT = FloatArray(size / 2) { sin(2 * PI * it / size).toFloat() }
    val input = FloatArray(size)

    fun bars(out: FloatArray, sampleRate: Int) {
        for (i in 0 until size) { re[i] = input[i] * window[i]; im[i] = 0f }
        fft()
        val hz = sampleRate.toDouble() / size
        for (b in out.indices) {
            val lo = 20 * 1000.0.pow(b.toDouble() / out.size)
            val hi = 20 * 1000.0.pow((b + 1.0) / out.size)
            val from = max(1, (lo / hz).toInt())
            val to = min(size / 2 - 1, max(from, (hi / hz).toInt()))
            var peak = 0f
            for (k in from..to) peak = max(peak, re[k] * re[k] + im[k] * im[k])
            // Hann has a coherent gain of 0.5. Tilt 3 dB/oct so music reads level.
            val db = 10 * log10(peak / (size / 4f * (size / 4f)) + 1e-12f)
            out[b] = db + 3f * (log10(lo / 1000) / log10(2.0)).toFloat()
        }
    }

    private fun fft() {
        var j = 0
        for (i in 1 until size) {
            var bit = size shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j or bit
            if (i < j) { val t = re[i]; re[i] = re[j]; re[j] = t }
        }
        var len = 2
        while (len <= size) {
            val half = len / 2
            val step = size / len
            var i = 0
            while (i < size) {
                for (k in 0 until half) {
                    val wr = cosT[k * step]; val wi = -sinT[k * step]
                    val a = i + k; val b = a + half
                    val xr = re[b] * wr - im[b] * wi
                    val xi = re[b] * wi + im[b] * wr
                    re[b] = re[a] - xr; im[b] = im[a] - xi
                    re[a] += xr; im[a] += xi
                }
                i += len
            }
            len = len shl 1
        }
    }
}

/** Streams a whole track once: waveform overview, sample peak and gated BS.1770 loudness. */
class TrackAnalyzer(private val sampleRate: Int, private val channels: Int, expectedFrames: Long, buckets: Int = 160) {
    private val shelf = shelf(sampleRate)
    private val pass = pass(sampleRate)
    private val state = Array(channels) { DoubleArray(4) }
    private val hop = sampleRate / 10
    private val hops = ArrayList<Double>()
    private var hopEnergy = 0.0
    private var hopFrames = 0
    private var peak = 0f
    private val bucketFrames = max(1L, expectedFrames / buckets)
    private val waveform = FloatArray(buckets)
    var frames = 0L
        private set

    fun add(data: FloatArray, count: Int) {
        for (n in 0 until count) {
            var top = 0f
            for (c in 0 until channels) {
                val x = data[n * channels + c]
                top = max(top, abs(x))
                val s = state[c]
                val y = shelf[0] * x + s[0]
                s[0] = shelf[1] * x - shelf[3] * y + s[1]
                s[1] = shelf[2] * x - shelf[4] * y
                val z = pass[0] * y + s[2]
                s[2] = pass[1] * y - pass[3] * z + s[3]
                s[3] = pass[2] * y - pass[4] * z
                hopEnergy += z * z
            }
            peak = max(peak, top)
            val b = (frames / bucketFrames).toInt()
            if (b < waveform.size) waveform[b] = max(waveform[b], top)
            frames++
            if (++hopFrames == hop) { hops += hopEnergy / hop; hopEnergy = 0.0; hopFrames = 0 }
        }
    }

    /** Integrated loudness in LUFS, or null for silence and very short files. */
    fun loudness(): Double? {
        if (hops.size < 4) return null
        val blocks = DoubleArray(hops.size - 3) { (hops[it] + hops[it + 1] + hops[it + 2] + hops[it + 3]) / 4 }
        fun lufs(e: Double) = -0.691 + 10 * log10(e)
        val loud = blocks.filter { it > 0 && lufs(it) > -70 }
        if (loud.isEmpty()) return null
        val gate = lufs(loud.average()) - 10
        return lufs(loud.filter { lufs(it) > gate }.average())
    }

    /** ReplayGain 2 reference level, -18 LUFS. */
    fun replayGain(): ReplayGain? = loudness()?.let { ReplayGain(trackGain = (-18 - it).toFloat(), trackPeak = peak, measured = true) }

    fun peaks(): String {
        val top = max(waveform.max(), 1e-4f)
        return waveform.joinToString("") { "%02x".format((sqrt(it / top) * 255).toInt()) }
    }

    // K-weighting for any sample rate, from the BS.1770 analogue prototypes.
    private companion object {
        fun shelf(sampleRate: Int): DoubleArray {
            val k = tan(PI * 1681.974450955533 / sampleRate)
            val q = 0.7071752369554196
            val vh = 10.0.pow(3.999843853973347 / 20)
            val vb = vh.pow(0.4996667741545416)
            val a0 = 1 + k / q + k * k
            return doubleArrayOf((vh + vb * k / q + k * k) / a0, 2 * (k * k - vh) / a0, (vh - vb * k / q + k * k) / a0, 2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0)
        }

        fun pass(sampleRate: Int): DoubleArray {
            val k = tan(PI * 38.13547087602444 / sampleRate)
            val q = 0.5003270373238773
            val a0 = 1 + k / q + k * k
            return doubleArrayOf(1.0, -2.0, 1.0, 2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0)
        }
    }
}
