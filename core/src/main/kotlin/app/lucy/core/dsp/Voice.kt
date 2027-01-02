package app.lucy.core.dsp

import app.lucy.core.LyricLine
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Cuts audio of any rate into overlapping windows of 16 kHz mono, which is what the listening model takes. */
class Windows(private val rate: Int, private val channels: Int, private val onWindow: (FloatArray) -> Unit) {
    private val step = rate / RATE.toDouble()
    /** Everything above 8 kHz has to go first, or it would fold back into the voice. */
    private val cut = min(1.0, 1 / step) * 0.94
    private val reach = ceil(ZEROS / cut).toInt()
    private val kernel = FloatArray((reach + 1) * FINE + 1) { i ->
        val x = i / FINE.toDouble()
        if (x >= reach) 0f else ((if (x == 0.0) cut else sin(PI * x * cut) / (PI * x)) * (0.5 + 0.5 * cos(PI * x / reach))).toFloat()
    }
    private var input = FloatArray(1 shl 16)
    private var have = reach
    /** Where in [input] the next output sample lies. The song begins after [reach] zeros. */
    private var at = reach.toDouble()
    private val window = FloatArray(SIZE)
    private var filled = 0

    fun add(data: FloatArray, frames: Int) {
        if (have + frames > input.size) input = input.copyOf(max(input.size * 2, have + frames))
        for (n in 0 until frames) {
            var sum = 0f
            for (c in 0 until channels) sum += data[n * channels + c]
            input[have++] = sum / channels
        }
        while (at + reach < have - 1) { put(sample()); at += step }
        val gone = floor(at).toInt() - reach
        if (gone > 0) { System.arraycopy(input, gone, input, 0, have - gone); have -= gone; at -= gone }
    }

    private fun sample(): Float {
        val first = ceil(at - reach).toInt().coerceAtLeast(0)
        val last = floor(at + reach).toInt()
        var sum = 0f
        for (i in first..last) sum += input[i] * kernel[(abs(i - at) * FINE).roundToInt()]
        return sum
    }

    private fun put(x: Float) {
        window[filled++] = x
        if (filled < SIZE) return
        onWindow(window)
        System.arraycopy(window, HOP, window, 0, SIZE - HOP)
        filled = SIZE - HOP
    }

    companion object {
        const val RATE = 16_000
        const val SIZE = 15_600
        const val HOP = 6_400
        private const val ZEROS = 12
        private const val FINE = 64
    }
}

/** How much singing and speaking there is, every 0.4 seconds of a song. One byte each. */
class VoiceCurve(private val sing: ByteArray, private val speak: ByteArray) {
    fun toBytes() = sing + speak

    /** Both as one line over time, [PER_SECOND] values a second. */
    private fun line(): FloatArray {
        fun even(b: ByteArray): FloatArray {
            val out = FloatArray(((b.size - 1) * EVERY + CENTRE * 2).times(PER_SECOND).toInt().coerceAtLeast(1)) { i ->
                val x = ((i / PER_SECOND.toDouble() - CENTRE) / EVERY).coerceIn(0.0, b.size - 1.0)
                val k = x.toInt().coerceAtMost(max(0, b.size - 2))
                val u = b[k].toInt() and 255; val v = b[min(k + 1, b.size - 1)].toInt() and 255
                (u + (v - u) * (x - k)).toFloat()
            }
            val mean = out.average().toFloat()
            val spread = sqrt(out.sumOf { ((it - mean) * (it - mean)).toDouble() } / out.size).toFloat().coerceAtLeast(1f)
            for (i in out.indices) out[i] = (out[i] - mean) / spread
            return out
        }
        val a = even(sing); val b = even(speak)
        return FloatArray(a.size) { a[it] + b[it] / 2 }
    }

    /**
     * How many seconds later than [lines] say the words are sung in this recording, or null when that can't be heard
     * clearly. Lyrics for a recording of the [sameLength] are most likely right, so more is asked before moving them far. Lays the pattern of sung lines and pauses over the voice at every shift and takes the best fit.
     */
    fun shiftOf(lines: List<LyricLine>, sameLength: Boolean = false): Double? {
        if (sing.size < 50) return null
        val voice = line()
        val sung = lines.indices.filter { lines[it].text.isNotBlank() }
        if (sung.size < 8) return null
        // Lyrics may have been timed to a longer recording.
        val size = max(voice.size, ((lines.last().time + 10) * PER_SECOND).toInt())
        val raw = FloatArray(size)
        for (i in sung) {
            val from = lines[i].time
            val next = lines.getOrNull(i + 1)?.time ?: Double.MAX_VALUE
            // Nobody holds a short line until the next one comes, and the pauses are what tells shifts apart.
            val to = min(next, from + 0.5 + 0.06 * lines[i].text.length)
            for (k in (from * PER_SECOND).toInt()..min(size - 1, (to * PER_SECOND).toInt())) raw[k] = 1f
        }
        // A window of the model is a second long, so its edges are soft.
        val words = FloatArray(size) { i -> var s = 0f; for (k in i - SOFT..i + SOFT) if (k in 0 until size) s += raw[k]; s / (2 * SOFT + 1) }
        val fit = DoubleArray(2 * REACH + 1) { match(voice, words, it - REACH) }
        val best = fit.indices.maxBy { fit[it] }
        val other = fit.indices.filter { abs(it - best) > 2 * PER_SECOND }.maxOf { fit[it] }
        if (fit[best] < CLEAR || fit[best] - other < AHEAD) return null
        if (sameLength && abs(best - REACH) > 2 * PER_SECOND && (fit[best] < 0.4 || fit[best] - other < 0.08)) return null
        return (best - REACH) / PER_SECOND.toDouble()
    }

    /** Correlation of the two where they overlap once the words come [shift] steps later. */
    private fun match(voice: FloatArray, words: FloatArray, shift: Int): Double {
        val v = max(0, shift); val w = max(0, -shift)
        val n = min(voice.size - v, words.size - w)
        if (n < voice.size / 2) return -1.0
        var sv = 0.0; var sw = 0.0; var vv = 0.0; var ww = 0.0; var vw = 0.0
        for (i in 0 until n) { val a = voice[v + i].toDouble(); val b = words[w + i].toDouble(); sv += a; sw += b; vv += a * a; ww += b * b; vw += a * b }
        return (vw - sv * sw / n) / sqrt((vv - sv * sv / n) * (ww - sw * sw / n) + 1e-9)
    }

    companion object {
        /** Seconds between two values, and from the start of a window to its middle. */
        private const val EVERY = Windows.HOP / Windows.RATE.toDouble()
        private const val CENTRE = Windows.SIZE / 2.0 / Windows.RATE
        private const val PER_SECOND = 10
        private const val SOFT = 4
        /** Steps to look each way: 45 seconds. */
        private const val REACH = 45 * PER_SECOND
        /** From seven songs whose true times are known, and the same songs with each other's lyrics. */
        private const val CLEAR = 0.33
        private const val AHEAD = 0.05

        /** A probability as a byte, on the scale where small ones still differ. */
        fun pack(p: Float): Byte = ((ln((p + 1e-4) / (1 - p + 1e-4)) + 9.3) * 12).roundToInt().coerceIn(0, 255).toByte()
        fun of(bytes: ByteArray) = VoiceCurve(bytes.copyOf(bytes.size / 2), bytes.copyOfRange(bytes.size / 2, bytes.size))
    }
}
