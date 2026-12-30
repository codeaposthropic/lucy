package app.lucy.core.dsp

import java.nio.ByteBuffer
import kotlin.math.min

/**
 * Apple Lossless decoder, 16 to 32 bit, up to 8 channels. Android has no guaranteed ALAC codec.
 * Follows Apple's reference decoder, which is published under the Apache License 2.0.
 */
class AlacDecoder(cookie: ByteArray) {
    val frameLength: Int
    val bitDepth: Int
    val channels: Int
    val sampleRate: Int
    private val pb: Int
    private val mb: Int
    private val kb: Int

    init {
        val c = ByteBuffer.wrap(cookie)
        require(cookie.size >= 24) { "Short ALAC header" }
        frameLength = c.getInt(0)
        bitDepth = cookie[5].toInt() and 255
        pb = cookie[6].toInt() and 255
        mb = cookie[7].toInt() and 255
        kb = cookie[8].toInt() and 255
        channels = cookie[9].toInt() and 255
        sampleRate = c.getInt(20)
        require(frameLength in 1..65_536 && channels in 1..8 && bitDepth in setOf(16, 20, 24, 32)) { "Unsupported ALAC layout" }
    }

    private val predictor = IntArray(frameLength)
    private val mixU = IntArray(frameLength)
    private val mixV = IntArray(frameLength)
    private val shifted = IntArray(frameLength * 2)

    /** Bytes per sample in the output: 16-bit stays 16, 20 and 24 become 24, 32 stays 32. */
    val outputBytes = when (bitDepth) { 16 -> 2; 32 -> 4; else -> 3 }
    val maxOutputSize = frameLength * channels * outputBytes

    /** Decodes one packet to little-endian interleaved PCM and returns the number of bytes written. */
    fun decode(packet: ByteArray, length: Int, out: ByteArray): Int {
        val bits = Bits(packet, length)
        var channel = 0
        var frames = frameLength
        while (true) {
            when (bits.read(3)) {
                0, 3 -> { frames = element(bits, 1, channel, out); channel += 1 }
                1 -> { frames = element(bits, 2, channel, out); channel += 2 }
                4 -> {
                    bits.read(4)
                    val align = bits.read(1)
                    var n = bits.read(8)
                    if (n == 255) n += bits.read(8)
                    if (align == 1) bits.align()
                    bits.skip(n * 8)
                }
                6 -> {
                    var n = bits.read(4)
                    if (n == 15) n += bits.read(8) - 1
                    bits.skip(n * 8)
                }
                7 -> return frames * channels * outputBytes
                else -> error("Unsupported ALAC element")
            }
        }
    }

    private fun element(bits: Bits, n: Int, channel: Int, out: ByteArray): Int {
        check(channel + n <= channels) { "Too many ALAC channels" }
        bits.skip(4 + 12)
        val partial = bits.read(1)
        val shiftBytes = bits.read(2)
        val escape = bits.read(1)
        check(shiftBytes != 3) { "Bad ALAC packet" }
        val frames = if (partial == 1) bits.read(32) else frameLength
        check(frames in 1..frameLength) { "Bad ALAC packet" }
        var mixBits = 0
        var mixRes = 0
        val shift = shiftBytes * 8
        if (escape == 0) {
            val chanBits = bitDepth - shift + n - 1
            mixBits = bits.read(8)
            mixRes = bits.read(8).toByte().toInt()
            val mode = IntArray(n); val den = IntArray(n); val factor = IntArray(n)
            val coefs = arrayOfNulls<IntArray>(n)
            for (c in 0 until n) {
                mode[c] = bits.read(4); den[c] = bits.read(4); factor[c] = bits.read(3)
                coefs[c] = IntArray(bits.read(5)).also { a -> for (i in a.indices) a[i] = bits.read(16).toShort().toInt() }
            }
            val low = bits.at
            if (shift > 0) bits.skip(shift * n * frames)
            for (c in 0 until n) {
                entropy(bits, frames, chanBits, pb * factor[c] / 4)
                if (mode[c] != 0) predict(predictor, predictor, frames, IntArray(31), 31, chanBits, 0)
                predict(predictor, if (c == 0) mixU else mixV, frames, coefs[c]!!, coefs[c]!!.size, chanBits, den[c])
            }
            if (shift > 0) {
                val resume = bits.at
                bits.at = low
                for (i in 0 until frames * n) shifted[i] = bits.read(shift)
                bits.at = resume
            }
        } else {
            val sign = 32 - bitDepth
            for (i in 0 until frames) {
                mixU[i] = bits.read(bitDepth) shl sign shr sign
                if (n == 2) mixV[i] = bits.read(bitDepth) shl sign shr sign
            }
        }
        val low = if (escape == 0) shift else 0
        val left20 = if (bitDepth == 20) 4 else 0
        val stride = channels * outputBytes
        for (i in 0 until frames) {
            var l = mixU[i]
            var r = 0
            if (n == 2) {
                val v = mixV[i]
                if (mixRes != 0) { l = l + v - ((mixRes * v) shr mixBits); r = l - v } else r = v
            }
            if (low > 0) { l = l shl low or shifted[i * n]; if (n == 2) r = r shl low or shifted[i * n + 1] }
            put(out, i * stride + channel * outputBytes, l shl left20)
            if (n == 2) put(out, i * stride + (channel + 1) * outputBytes, r shl left20)
        }
        return frames
    }

    private fun put(out: ByteArray, at: Int, v: Int) {
        out[at] = v.toByte()
        out[at + 1] = (v shr 8).toByte()
        if (outputBytes > 2) out[at + 2] = (v shr 16).toByte()
        if (outputBytes > 3) out[at + 3] = (v shr 24).toByte()
    }

    /** Adaptive Golomb decoding into [predictor]. */
    private fun entropy(bits: Bits, samples: Int, maxSize: Int, pbLocal: Int) {
        var mean = mb
        var zmode = 0
        var c = 0
        while (c < samples) {
            var k = min(31 - Integer.numberOfLeadingZeros((mean ushr 9) + 3), kb)
            val n = golomb(bits, (1 shl k) - 1, k, maxSize)
            val code = n + zmode
            predictor[c++] = (code + 1 ushr 1) * (-(code and 1) or 1)
            mean = pbLocal * code + mean - (pbLocal * mean shr 9)
            if (Integer.compareUnsigned(n, 0xFFFF) > 0) mean = 0xFFFF
            zmode = 0
            if (mean shl 2 < 512 && c < samples) {
                zmode = 1
                k = Integer.numberOfLeadingZeros(mean) - 24 + (mean + 16 shr 6)
                val run = golombRun(bits, ((1 shl k) - 1) and ((1 shl kb) - 1), k)
                check(run <= samples - c) { "Bad ALAC packet" }
                repeat(run) { predictor[c++] = 0 }
                if (run >= 65_535) zmode = 0
                mean = 0
            }
        }
    }

    private fun golomb(bits: Bits, m: Int, k: Int, maxBits: Int): Int {
        val prefix = bits.ones(9)
        if (prefix == 9) return bits.read(maxBits)
        if (k == 1) return prefix
        val v = bits.peek(k)
        if (v > 1) { bits.skip(k); return prefix * m + v - 1 }
        bits.skip(k - 1)
        return prefix * m
    }

    private fun golombRun(bits: Bits, m: Int, k: Int): Int {
        val prefix = bits.ones(9)
        if (prefix == 9) return bits.read(16)
        val v = if (k == 0) 0 else bits.peek(k)
        if (v > 1) { bits.skip(k); return prefix * m + v - 1 }
        bits.skip(k - 1)
        return prefix * m
    }

    /** Sign-sign LMS prediction. [active] 31 means plain first-order. */
    private fun predict(pc: IntArray, out: IntArray, num: Int, coefs: IntArray, active: Int, chanBits: Int, den: Int) {
        val sign = 32 - chanBits
        out[0] = pc[0]
        if (active == 0) { if (pc !== out) pc.copyInto(out, 0, 0, num); return }
        if (active == 31) {
            for (i in 1 until num) out[i] = pc[i] + out[i - 1] shl sign shr sign
            return
        }
        for (i in 1..min(active, num - 1)) out[i] = pc[i] + out[i - 1] shl sign shr sign
        val half = if (den > 0) 1 shl (den - 1) else 0
        for (i in active + 1 until num) {
            val top = out[i - active - 1]
            var sum = 0
            for (j in 0 until active) sum += coefs[j] * (out[i - 1 - j] - top)
            val residual = pc[i]
            out[i] = residual + top + (sum + half shr den) shl sign shr sign
            var left = residual
            if (residual > 0) {
                for (j in active - 1 downTo 0) {
                    val d = top - out[i - 1 - j]
                    val s = Integer.signum(d)
                    coefs[j] = (coefs[j] - s).toShort().toInt()
                    left -= (active - j) * (s * d shr den)
                    if (left <= 0) break
                }
            } else if (residual < 0) {
                for (j in active - 1 downTo 0) {
                    val d = top - out[i - 1 - j]
                    val s = -Integer.signum(d)
                    coefs[j] = (coefs[j] - s).toShort().toInt()
                    left -= (active - j) * (s * d shr den)
                    if (left >= 0) break
                }
            }
        }
    }

    private class Bits(private val data: ByteArray, length: Int) {
        private val limit = length * 8
        var at = 0

        fun peek(n: Int): Int {
            var v = 0L
            val first = at ushr 3
            for (i in 0 until 5) v = v shl 8 or (if (first + i < data.size) data[first + i].toLong() and 255 else 0)
            return (v ushr (40 - (at and 7) - n) and ((1L shl n) - 1)).toInt()
        }

        fun read(n: Int): Int {
            if (n == 0) return 0
            check(at + n <= limit) { "Truncated ALAC packet" }
            return peek(n).also { at += n }
        }

        /** Counts leading ones up to [max] and steps over them and the closing zero. */
        fun ones(max: Int): Int {
            var n = 0
            while (n < max && read(1) == 1) n++
            return n
        }

        fun skip(n: Int) { at += n; check(at <= limit) { "Truncated ALAC packet" } }
        fun align() { at = (at + 7) and 7.inv() }
    }
}
