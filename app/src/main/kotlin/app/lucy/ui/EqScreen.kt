package app.lucy.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import app.lucy.R
import app.lucy.core.EqPoint
import app.lucy.core.EqSettings
import app.lucy.core.dsp.MAX_POINTS
import app.lucy.core.GainMode
import app.lucy.core.dsp.BAND_HZ
import app.lucy.core.dsp.EQ_RANGE_DB
import app.lucy.core.dsp.SpectrumAnalyzer
import app.lucy.core.dsp.autoPreampDb
import app.lucy.core.dsp.curve
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

private fun db(v: Float) = if (abs(v) < 0.05f) "0.0" else "%+.1f".format(java.util.Locale.ROOT, v)
private fun hz(v: Float) = if (v >= 1000) "${(v / 1000).roundToInt()}k" else "${v.roundToInt()}"

@Composable
fun EqScreen(padding: PaddingValues) {
    val model = LocalModel.current
    val s by model.settings.collectAsState()
    val now by model.now.collectAsState()
    val update = model.app.settings::update
    val preamp = if (s.autoPreamp) autoPreampDb(s.eq) else s.manualPreampDb
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding)) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Label("EQ", Type.hero)
                Label("Saved for ${s.profile.name}", Type.small, Ink.soft)
            }
            AbSwitch(s.tuned) { on -> update { it.copy(tuned = on) } }
        }
        if (now.video) Row(Modifier.padding(horizontal = 20.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Ink.raised).padding(14.dp)) {
            Glyph(R.drawable.ic_circle_alert, accent, 18.dp)
            Label("YouTube is playing. Its sound goes straight to the phone, so the EQ has no effect on it. Use EQ 30s to hear a clip through these settings.", Type.small, Ink.soft, Modifier.padding(start = 10.dp), lines = 5)
        }
        CurveView(s.eq, preamp, s.tuned, Modifier.padding(horizontal = 20.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(top = 12.dp)) {
            for (i in 0 until 10) Band(hz(BAND_HZ[i]), s.eq.bands[i], Modifier.weight(1f)) { v -> model.setEq(s.eq.copy(bands = s.eq.bands.toMutableList().also { it[i] = v })) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (p in s.presets) Choice(p.name, s.profile.presetId == p.id && s.profile.eq == null) { model.usePreset(p.id) }
        }
        PresetTools()
        QuietButton("Set up your own earphones", R.drawable.ic_headphones, Modifier.padding(horizontal = 20.dp).padding(top = 10.dp)) { model.sheet = Sheet.Earphones }
        Spacer(Modifier.height(8.dp))
        LineSlider("Bass shelf", "105 Hz", s.eq.bass) { model.setEq(s.eq.copy(bass = it)) }
        LineSlider("Air shelf", "10 kHz", s.eq.air) { model.setEq(s.eq.copy(air = it)) }

        FineFilters(s.eq)

        SectionTitle("Headroom")
        SwitchRow("Automatic preamp", "Lowers the level by the tallest boost so that the EQ can't clip. With the limiter on, songs get the loudness this costs back.", s.autoPreamp) { on -> update { it.copy(autoPreamp = on, manualPreampDb = preamp) } }
        LineSlider("Preamp", if (s.autoPreamp) "Automatic" else "Manual", preamp, enabled = !s.autoPreamp, range = -24f..6f) { v -> update { it.copy(manualPreampDb = v) } }
        SwitchRow("True-peak limiter", "Holds the output under -1 dBTP. Quiet when there is nothing to do.", s.limiter) { on -> update { it.copy(limiter = on) } }
        Meter()

        SectionTitle("Playback")
        Setting("ReplayGain", "Evens out loudness between songs. Untagged files are measured on this phone.") {
            Choices(GainMode.entries, s.gainMode, { when (it) { GainMode.OFF -> "Off"; GainMode.TRACK -> "By song"; GainMode.ALBUM -> "By album" } }) { m -> update { it.copy(gainMode = m) } }
        }
        LineSlider("Volume", "On top of the phone's volume", s.volume, range = 0f..1f, text = { "${(it * 100).roundToInt()}%" }, step = 0.01f, zero = 1f) { v -> update { it.copy(volume = v) } }
        SwitchRow("Extra loud", "For headphones that stay too quiet at full volume. Loud parts are pressed together a little.", s.extraLoud) { on -> update { it.copy(extraLoud = on) } }
        LineSlider("Crossfade", "Between songs", s.crossfadeSeconds.toFloat(), range = 0f..12f, text = { if (it < 0.5f) "Off" else "${it.roundToInt()} s" }, step = 1f) { v -> update { it.copy(crossfadeSeconds = v.roundToInt()) } }
        SwitchRow("Keep albums gapless", "Songs from the same album join without a gap or a fade.", s.gaplessAlbums) { on -> update { it.copy(gaplessAlbums = on) } }
        SwitchRow("Mix on the beat", "During a crossfade the next song starts on the beat, at the same tempo, like a DJ would. Songs without a steady beat, or too far apart, fade as usual." + if (s.crossfadeSeconds == 0) " Turns on a crossfade of 8 seconds." else "", s.beatMatch) { on -> update { it.copy(beatMatch = on, crossfadeSeconds = if (on && it.crossfadeSeconds == 0) 8 else it.crossfadeSeconds) } }
        SwitchRow("Go on with similar songs", "When the queue ends, Lucy picks songs that fit from your library and from the free music on Audius.", s.autoplay) { on -> update { it.copy(autoplay = on) } }
        Setting("Speed and pitch", if (s.speed == 1f && s.pitch == 0f) "As recorded" else "%.2f×, %+.1f semitones".format(java.util.Locale.ROOT, s.speed, s.pitch)) { QuietButton("Change", R.drawable.ic_gauge, Modifier.padding(horizontal = 20.dp)) { model.sheet = Sheet.Speed } }
        SwitchRow("Keep playing over games", "Other apps' sound won't pause Lucy. Calls still do.", s.playOverOthers) { on -> update { it.copy(playOverOthers = on) } }
        SwitchRow("Lyrics on the lock screen", "The line being sung takes the title's place on the lock screen and Bluetooth displays.", s.lockScreenLyrics) { on -> update { it.copy(lockScreenLyrics = on) } }
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun Setting(title: String, note: String, content: @Composable () -> Unit) {
    Column(Modifier.padding(vertical = 10.dp)) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 10.dp)) { Label(title, Type.row); Label(note, Type.small, Ink.faint, lines = 3) }
        content()
    }
}

/** Parametric filters: any frequency, any width. */
@Composable
private fun FineFilters(eq: EqSettings) {
    val model = LocalModel.current
    fun set(points: List<EqPoint>) = model.setEq(eq.copy(points = points))
    SectionTitle("Fine filters", note = "Up to $MAX_POINTS on top of the ten bands, at any frequency and width.")
    for ((i, p) in eq.points.withIndex()) {
        fun change(n: EqPoint) = set(eq.points.toMutableList().also { it[i] = n })
        Row(Modifier.padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Label("Filter ${i + 1}", Type.row, accent, Modifier.weight(1f))
            IconAction(R.drawable.ic_trash_2, "Remove filter ${i + 1}", Ink.faint, 18.dp) { set(eq.points.filterIndexed { k, _ -> k != i }) }
        }
        LineSlider("Frequency", "", log10(p.hz), range = 1.301f..4.301f, text = { v -> 10f.pow(v).let { if (it >= 1000) "%.1f kHz".format(java.util.Locale.ROOT, it / 1000) else "${it.roundToInt()} Hz" } }, step = 0.01f) { change(p.copy(hz = 10f.pow(it))) }
        LineSlider("Gain", "", p.gain) { change(p.copy(gain = it)) }
        LineSlider("Width (Q)", "Higher is narrower", log10(p.q), range = -0.523f..1f, text = { "%.2f".format(java.util.Locale.ROOT, 10f.pow(it)) }, step = 0.01f) { change(p.copy(q = 10f.pow(it))) }
    }
    if (eq.points.size < MAX_POINTS) QuietButton("Add a filter", R.drawable.ic_plus, Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) { set(eq.points + EqPoint(listOf(1000f, 3000f, 200f, 6000f, 60f, 9000f)[eq.points.size], 0f)) }
}

@Composable
private fun PresetTools() {
    val model = LocalModel.current
    val s by model.settings.collectAsState()
    var naming by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    val custom = s.customPresets.firstOrNull { it.id == s.profile.presetId && s.profile.eq == null }
    if (naming) Field(name, "Name this preset", Modifier.padding(horizontal = 20.dp), action = androidx.compose.ui.text.input.ImeAction.Done, onSubmit = { model.savePreset(name); name = ""; naming = false }) { name = it }
    else Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (s.profile.eq != null) {
            QuietButton("Save as preset", R.drawable.ic_plus) { naming = true }
            QuietButton("Undo", R.drawable.ic_refresh_cw) { model.usePreset(s.profile.presetId) }
        } else if (custom != null) QuietButton("Delete ${custom.name}", R.drawable.ic_trash_2) { model.deletePreset(custom.id) }
    }
}

/** Live spectrum of the output, with the exact response of the filters drawn over it. */
@Composable
private fun CurveView(eq: EqSettings, preamp: Float, tuned: Boolean, modifier: Modifier) {
    val model = LocalModel.current
    val now by model.now.collectAsState()
    val playing = now.playing && !now.video
    val points = remember(eq) { eq.curve(140) }
    val analyzer = remember { SpectrumAnalyzer() }
    val bars = remember { FloatArray(54) { -90f } }
    val fresh = remember { FloatArray(54) }
    var frame by remember { mutableIntStateOf(0) }
    LaunchedEffect(playing) {
        while (true) {
            if (playing) { model.app.bus.tap.read(analyzer.input, model.app.bus.lagFrames); analyzer.bars(fresh, model.app.bus.tap.sampleRate) } else fresh.fill(-90f)
            var moving = false
            for (i in bars.indices) { val t = fresh[i].coerceAtLeast(-90f); bars[i] += (t - bars[i]) * if (t > bars[i]) 0.55f else 0.14f; if (bars[i] > -88f) moving = true }
            frame++
            if (!playing && !moving) break
            delay(33)
        }
    }
    val color = accent
    Canvas(modifier.fillMaxWidth().height(190.dp).clip(RoundedCornerShape(14.dp)).background(Ink.surface).semantics { contentDescription = "EQ response curve, preamp ${db(preamp)} decibels" }) {
        frame
        val range = 15f
        fun y(v: Float) = size.height * (0.5f - v / (range * 2))
        val step = size.width / bars.size
        for (i in bars.indices) {
            val h = ((bars[i] + 78) / 78f).coerceIn(0f, 1f) * size.height
            drawRoundRect(color.copy(alpha = 0.20f), Offset(i * step + 1.dp.toPx(), size.height - h), Size(step - 2.dp.toPx(), h), CornerRadius(2.dp.toPx()))
        }
        for (v in listOf(-12f, -6f, 0f, 6f, 12f)) drawLine(Ink.line.copy(alpha = if (v == 0f) 1f else 0.55f), Offset(0f, y(v)), Offset(size.width, y(v)), 1.dp.toPx())
        for (f in listOf(100f, 1000f, 10000f)) { val x = size.width * (log10(f / 20) / 3f); drawLine(Ink.line.copy(alpha = 0.55f), Offset(x, 0f), Offset(x, size.height), 1.dp.toPx()) }
        val path = Path()
        for (i in points.indices) { val x = size.width * i / (points.size - 1); val v = y(points[i]); if (i == 0) path.moveTo(x, v) else path.lineTo(x, v) }
        val fill = Path().apply { addPath(path); lineTo(size.width, y(0f)); lineTo(0f, y(0f)); close() }
        val shown = if (tuned) color else Ink.faint
        drawPath(fill, Brush.verticalGradient(listOf(shown.copy(alpha = 0.24f), shown.copy(alpha = 0.06f))))
        drawPath(path, shown, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
private fun Band(label: String, value: Float, modifier: Modifier, onChange: (Float) -> Unit) {
    val change by rememberUpdatedState(onChange)
    val current by rememberUpdatedState(value)
    val color = accent
    fun snap(v: Float) = ((v * 2).roundToInt() / 2f).coerceIn(-EQ_RANGE_DB, EQ_RANGE_DB)
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Label(db(value).removeSuffix(".0"), Type.mono.copy(fontSize = Type.mono.fontSize * 0.88f), if (value == 0f) Ink.faint else Ink.text)
        Canvas(
            Modifier.fillMaxWidth().height(168.dp)
                .semantics { contentDescription = "$label hertz"; progressBarRangeInfo = ProgressBarRangeInfo(value, -EQ_RANGE_DB..EQ_RANGE_DB, 47); setProgress { change(snap(it)); true } }
                .pointerInput(Unit) { detectTapGestures(onDoubleTap = { change(0f) }) }
                .pointerInput(Unit) {
                    var v = 0f
                    detectDragGestures(onDragStart = { v = current }) { c, d ->
                        c.consume()
                        v = (v - d.y / (size.height * 0.88f) * EQ_RANGE_DB * 2).coerceIn(-EQ_RANGE_DB, EQ_RANGE_DB)
                        if (snap(v) != current) change(snap(v))
                    }
                },
        ) {
            val x = size.width / 2
            val pad = size.height * 0.06f
            fun y(v: Float) = pad + (size.height - pad * 2) * (0.5f - v / (EQ_RANGE_DB * 2))
            drawLine(Ink.line, Offset(x, pad), Offset(x, size.height - pad), 3.dp.toPx(), StrokeCap.Round)
            drawLine(color, Offset(x, y(0f)), Offset(x, y(value)), 3.dp.toPx(), StrokeCap.Round)
            drawRoundRect(if (value == 0f) Ink.soft else color, Offset(x - 9.dp.toPx(), y(value) - 5.dp.toPx()), Size(18.dp.toPx(), 10.dp.toPx()), CornerRadius(5.dp.toPx()))
        }
        Label(label, Type.mono.copy(fontSize = Type.mono.fontSize * 0.88f), Ink.faint)
    }
}

@Composable
fun LineSlider(
    title: String, note: String, value: Float, enabled: Boolean = true, range: ClosedFloatingPointRange<Float> = -EQ_RANGE_DB..EQ_RANGE_DB,
    text: (Float) -> String = { "${db(it)} dB" }, step: Float = 0.5f, zero: Float = 0f, onChange: (Float) -> Unit,
) {
    val c = if (enabled) accent else Ink.faint
    Column(Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Label(title, Type.row)
            Label(note, Type.small, Ink.faint, Modifier.weight(1f).padding(start = 8.dp))
            Label(text(value), Type.mono, if (value == zero) Ink.soft else Ink.text)
        }
        Slider(
            value.coerceIn(range), { onChange((it / step).roundToInt() * step) }, enabled = enabled, valueRange = range,
            modifier = Modifier.semantics { contentDescription = title },
            colors = SliderDefaults.colors(thumbColor = c, activeTrackColor = c, inactiveTrackColor = Ink.line, disabledThumbColor = Ink.faint, disabledActiveTrackColor = Ink.faint, disabledInactiveTrackColor = Ink.line),
        )
    }
}

@Composable
private fun Meter() {
    val model = LocalModel.current
    val now by model.now.collectAsState()
    var gr by remember { mutableStateOf(0f) }
    val format by model.app.bus.format.collectAsState()
    LaunchedEffect(now.playing) { while (now.playing) { val v = model.app.bus.limiterDb; gr = if (v < gr) v else gr * 0.85f; delay(80) }; gr = 0f }
    Row(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Label("Limiter now", Type.small, Ink.faint)
        Box(Modifier.padding(horizontal = 10.dp).weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Ink.line)) { Box(Modifier.fillMaxWidth((-gr / 12f).coerceIn(0f, 1f)).height(4.dp).background(accent)) }
        Label("${db(gr)} dB", Type.mono, Ink.soft, Modifier.width(62.dp))
    }
    format?.let { (rate, depth) -> Label("Signal path: ${rate / 1000.0} kHz $depth in, 32-bit float out", Type.mono, Ink.faint, Modifier.padding(horizontal = 20.dp, vertical = 4.dp), lines = 2) }
}
