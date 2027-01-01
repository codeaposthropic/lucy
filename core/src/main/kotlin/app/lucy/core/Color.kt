package app.lucy.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Artwork colour, as opaque 0xRRGGBB. */
object ArtColor {
    const val BASE = 0x050507
    const val FALLBACK = 0xC9B79C

    fun luminance(rgb: Int): Double {
        fun ch(v: Int): Double { val c = v / 255.0; return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * ch(rgb shr 16 and 255) + 0.7152 * ch(rgb shr 8 and 255) + 0.0722 * ch(rgb and 255)
    }

    /** WCAG contrast ratio. */
    fun contrast(a: Int, b: Int): Double {
        val x = luminance(a); val y = luminance(b)
        return (max(x, y) + 0.05) / (min(x, y) + 0.05)
    }

    fun toHsl(rgb: Int): DoubleArray {
        val r = (rgb shr 16 and 255) / 255.0; val g = (rgb shr 8 and 255) / 255.0; val b = (rgb and 255) / 255.0
        val hi = max(r, max(g, b)); val lo = min(r, min(g, b))
        val l = (hi + lo) / 2
        val d = hi - lo
        if (d == 0.0) return doubleArrayOf(0.0, 0.0, l)
        val h = when (hi) { r -> ((g - b) / d) % 6; g -> (b - r) / d + 2; else -> (r - g) / d + 4 }
        return doubleArrayOf((h * 60 + 360) % 360, d / (1 - abs(2 * l - 1)), l)
    }

    fun fromHsl(h: Double, s: Double, l: Double): Int {
        fun f(n: Int): Int {
            val k = (n + h / 30) % 12
            return (255 * (l - s * min(l, 1 - l) * max(-1.0, min(k - 3, min(9 - k, 1.0))))).roundToInt().coerceIn(0, 255)
        }
        return (f(0) shl 16) or (f(8) shl 8) or f(4)
    }

    /** Keeps the hue, tames neon, and lifts lightness until the colour reads at 7:1 on the background. */
    fun clamp(rgb: Int): Int {
        val (h, s, l0) = toHsl(rgb)
        val sat = if (s < 0.08) s else s.coerceIn(0.38, 0.82)
        var l = l0.coerceIn(0.5, 0.78)
        var out = fromHsl(h, sat, l)
        while (contrast(out, BASE) < 7 && l < 0.92) { l += 0.02; out = fromHsl(h, sat, l) }
        return out
    }

    /** The same colour, dark enough to read on a light page. */
    fun onLight(rgb: Int): Int {
        val (h, s, l0) = toHsl(rgb)
        var l = l0.coerceAtMost(0.5)
        var out = fromHsl(h, s, l)
        while (contrast(out, 0xFAF9F6) < 4.6 && l > 0.1) { l -= 0.02; out = fromHsl(h, s, l) }
        return out
    }

    /**
     * A cover's colour as a quiet background to read on. The hue stays, and the lightness goes as low, or on a light
     * page as high, as grey text needs. White, yellow and black covers all end up equally easy on the eyes.
     */
    fun backdrop(rgb: Int, light: Boolean): Int {
        val (h, s, l0) = toHsl(rgb)
        val sat = s.coerceAtMost(0.5)
        var l = l0
        var out = fromHsl(h, sat, l)
        if (light) while (luminance(out) < 0.78 && l < 1) { l += 0.01; out = fromHsl(h, sat, l.coerceAtMost(1.0)) }
        else while (luminance(out) > 0.035 && l > 0) { l -= 0.01; out = fromHsl(h, sat, l.coerceAtLeast(0.0)) }
        return out
    }

    /** Text colour for use on top of [rgb]. */
    fun inkOn(rgb: Int) = if (contrast(rgb, BASE) >= contrast(rgb, 0xFFFFFF)) BASE else 0xFFFFFF

    /** Dominant vivid colour: a hue histogram weighted by saturation and mid lightness. */
    fun extract(argb: IntArray): Int? {
        val bins = Array(24) { DoubleArray(4) }
        val grey = DoubleArray(4)
        fun add(bin: DoubleArray, rgb: Int, w: Double) {
            bin[0] += w; bin[1] += (rgb shr 16 and 255) * w; bin[2] += (rgb shr 8 and 255) * w; bin[3] += (rgb and 255) * w
        }
        for (p in argb) {
            if (p ushr 24 < 128) continue
            add(grey, p, 1.0)
            val (h, s, l) = toHsl(p)
            if (l < 0.08 || l > 0.96 || s < 0.12) continue
            add(bins[(h / 15).toInt() % 24], p, s * s * (1 - abs(l - 0.55)))
        }
        if (grey[0] == 0.0) return null
        val best = bins.maxBy { it[0] }
        // A few coloured pixels on a monochrome sleeve are noise.
        val pick = if (best[0] > grey[0] * 0.004) best else grey
        fun c(i: Int) = (pick[i] / pick[0]).roundToInt().coerceIn(0, 255)
        return (c(1) shl 16) or (c(2) shl 8) or c(3)
    }
}
