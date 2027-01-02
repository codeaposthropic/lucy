package app.lucy.core

import app.lucy.core.dsp.*
import kotlin.math.*
import kotlin.test.*

class DspTest {
    private val rate = 48_000
    private fun sine(hz: Double, amp: Double, frames: Int, phase: Double = 0.0) = FloatArray(frames * 2) { (amp * sin(2 * PI * hz * (it / 2) / rate + phase)).toFloat() }
    private fun rms(x: FloatArray, from: Int) = sqrt(x.drop(from).sumOf { it.toDouble() * it } / (x.size - from))
    private fun run(chain: DspChain, x: FloatArray, p: DspParams, rg: Float = 0f) = x.copyOf().also { chain.process(it, it.size / 2, p, rg) }

    @Test fun `measured gain matches the drawn curve at every band`() {
        val eq = EqSettings(listOf(6f, -4f, 3f, 0f, -6f, 5f, 2f, -3f, 4f, -2f), 3f, 2f)
        val pre = autoPreampDb(eq)
        for (hz in BAND_HZ) {
            val x = sine(hz.toDouble(), 0.2, rate)
            val y = run(DspChain(rate, 2), x, DspParams(eq, pre, limiter = false))
            val got = 20 * log10(rms(y, rate) / rms(x, rate))
            val want = eq.filters(rate).sumOf { it.magnitudeDb(hz.toDouble(), rate) } + pre
            assertEquals(want, got, 0.12, "at $hz Hz")
        }
    }

    @Test fun `auto preamp cancels the tallest point`() {
        for (p in Presets.ALL) assertTrue(p.eq.curve(400).max() + autoPreampDb(p.eq) <= 0.05f, p.name)
        assertEquals(0f, autoPreampDb(EqSettings.FLAT))
        assertTrue(autoPreampDb(EqSettings(List(10) { 12f }, 12f, 12f)) < -12f)
    }

    @Test fun `flat chain is bit transparent apart from its delay`() {
        val c = DspChain(rate, 2)
        val x = sine(997.0, 0.5, 4800)
        val y = run(c, x, DspParams())
        val d = c.latencyFrames * 2
        for (i in 0 until x.size - d) assertEquals(x[i], y[i + d], 1e-6f)
        val tail = c.drain(DspParams())
        assertEquals(d, tail.size)
        for (i in 0 until d) assertEquals(x[x.size - d + i], tail[i], 1e-6f)
    }

    @Test fun `limiter holds the ceiling, between samples too`() {
        // fs/4 at 45 degrees: samples read 0.707 while the real wave reaches 1.0, here at +6 dB.
        for ((hz, phase) in listOf(12_000.0 to PI / 4, 997.0 to 0.0, 60.0 to 0.0)) {
            val y = run(DspChain(rate, 2), sine(hz, 2.0, rate, phase), DspParams())
            val truePeak = if (hz == 12_000.0) y.drop(rate).maxOf { abs(it) } * sqrt(2f) else y.drop(rate / 2).maxOf { abs(it) }
            assertTrue(20 * log10(truePeak) <= -0.8f, "$hz Hz reached ${20 * log10(truePeak)} dBTP")
        }
        val quiet = sine(997.0, 0.5, 4800)
        assertEquals(0.5f, run(DspChain(rate, 2), quiet, DspParams()).max(), 1e-3f)
    }

    @Test fun `limiter catches a sudden burst without overshoot`() {
        val x = FloatArray(rate) { if (it / 2 in 5000..5200) 1.9f * (if (it / 2 % 40 < 20) 1 else -1) else 0.05f }
        assertTrue(run(DspChain(rate, 2), x, DspParams()).maxOf { abs(it) } <= dbToGain(-0.98f))
    }

    @Test fun `ab switch is loudness matched and does not click`() {
        val eq = Presets.ALL.first { it.id == "vocal" }.eq
        val pre = autoPreampDb(eq)
        val p = DspParams(eq, pre, rawMatchDb = loudnessShiftDb(eq, pre))
        val c = DspChain(rate, 2)
        val x = sine(200.0, 0.4, rate)
        run(c, x, p)
        val y = run(c, x, p.copy(tuned = false))
        var jump = 0f
        for (i in 2 until y.size) jump = max(jump, abs(y[i] - y[i - 2]))
        assertTrue(jump < 0.4 * 2 * PI * 200 / rate * 1.6, "jump $jump")
        assertTrue(p.rawMatchDb < 0)
    }

    @Test fun `loudness meter reads the EBU reference tone`() {
        // EBU 3341 case 1: 1 kHz stereo sine at -23 dBFS is -23 LUFS.
        for (sr in listOf(44_100, 48_000, 96_000)) {
            val a = TrackAnalyzer(sr, 2, sr * 5L)
            val x = FloatArray(sr * 10) { (10.0.pow(-23 / 20.0) * sin(2 * PI * 1000 * (it / 2) / sr)).toFloat() }
            a.add(x, sr * 5)
            assertEquals(-23.0, a.loudness()!!, 0.1)
            assertEquals(5f, a.replayGain()!!.trackGain!!, 0.1f)
            assertEquals(320, a.peaks().length)
        }
    }

    @Test fun `replay gain never pushes a known peak over full scale`() {
        assertEquals(0f, replayGainDb(GainMode.TRACK, ReplayGain(6f, trackPeak = 1f), limiter = false))
        assertEquals(3f, replayGainDb(GainMode.TRACK, ReplayGain(6f, trackPeak = 1f)))
        assertEquals(-4f, replayGainDb(GainMode.TRACK, ReplayGain(-12f, -10f, 1f)))
        assertEquals(-2f, replayGainDb(GainMode.ALBUM, ReplayGain(-12f, -10f, 1f)))
        assertEquals(0f, replayGainDb(GainMode.OFF, ReplayGain(-7f)))
    }

    @Test fun `the limiter lets the loudness an EQ costs come back`() {
        for (p in Presets.ALL) {
            val pre = autoPreampDb(p.eq); val more = makeupDb(p.eq, pre, limiter = true)
            assertEquals(0f, makeupDb(p.eq, pre, limiter = false))
            assertTrue(more in 0f..6f)
            val loud = run(DspChain(rate, 2), sine(1000.0, 0.99, rate), DspParams(p.eq, pre + more + 5f, limiter = true), 3f)
            assertTrue(loud.maxOf { kotlin.math.abs(it) } <= 1f, p.name)
        }
    }

    @Test fun `volume curve`() {
        assertEquals(0f, volumeToGain(0f)); assertEquals(1f, volumeToGain(1f))
        assertTrue(volumeToGain(.5f) in 0.02f..0.05f)
        for (i in 1..100) assertTrue(volumeToGain(i / 100f) > volumeToGain((i - 1) / 100f))
    }

    @Test fun `spectrum finds a tone`() {
        val tap = SpectrumTap(); val an = SpectrumAnalyzer()
        tap.write(sine(1000.0, 0.5, rate), rate, 2)
        tap.read(an.input, 1000)
        val bars = FloatArray(60); an.bars(bars, rate)
        assertEquals(33.5, bars.indices.maxBy { bars[it] }.toDouble(), 1.0)
    }

    @Test fun `demo songs render clean audio`() {
        for (t in DemoSynth.tracks()) {
            val x = DemoSynth.render(t.id)
            assertEquals(48 * 48_000 * 2, x.size)
            assertEquals(0.8f, x.maxOf { abs(it) }, 0.05f)
            assertTrue(x.all { it.isFinite() } && x[0] == 0f)
            assertTrue(DemoSynth.lyrics(t.id)!!.synced)
        }
    }
}
