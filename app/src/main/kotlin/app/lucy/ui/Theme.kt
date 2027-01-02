package app.lucy.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.lucy.data.Look
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.lucy.R
import app.lucy.core.ArtColor

class Palette(val base: Color, val surface: Color, val raised: Color, val line: Color, val text: Color, val soft: Color, val faint: Color)

private val Night = Palette(Color(0xFF050507), Color(0xFF0F0F13), Color(0xFF19191F), Color(0xFF26262E), Color(0xFFF3F2EF), Color(0xFFABAAB2), Color(0xFF7F7E89))
private val Day = Palette(Color(0xFFFAF9F6), Color(0xFFF0EEE9), Color(0xFFE6E3DC), Color(0xFFD3CFC6), Color(0xFF17161A), Color(0xFF4C4A52), Color(0xFF6A6871))

/** The colours that are not the accent. Every screen reads them here, so one change repaints them all. */
object Ink {
    var light by mutableStateOf(false)
    private val now get() = if (light) Day else Night
    val base get() = now.base
    val surface get() = now.surface
    val raised get() = now.raised
    val line get() = now.line
    val text get() = now.text
    val soft get() = now.soft
    val faint get() = now.faint
}

/** What can be chosen instead of the cover's colour. */
val COLORS = listOf("Sand" to 0xC9B79C, "Rose" to 0xE58FA3, "Coral" to 0xEF8F6B, "Gold" to 0xE0B84C, "Mint" to 0x7CC9A2, "Sky" to 0x7DB4E6, "Violet" to 0xB39BE8)

@OptIn(ExperimentalTextApi::class)
private fun family(id: Int, vararg weights: Int) = FontFamily(weights.map { Font(id, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it))) })

private val Jakarta = family(R.font.plus_jakarta_sans, 600, 700, 800)
private val DmSans = family(R.font.dm_sans, 400, 500, 600)
private val Mono = family(R.font.jetbrains_mono, 400, 500)

object Type {
    val hero = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.ExtraBold, fontSize = 28.sp, lineHeight = 33.sp, letterSpacing = (-0.02).em)
    val title = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.Bold, fontSize = 19.sp, lineHeight = 24.sp, letterSpacing = (-0.01).em)
    val row = TextStyle(fontFamily = DmSans, fontWeight = FontWeight.Medium, fontSize = 15.sp, lineHeight = 20.sp)
    val body = TextStyle(fontFamily = DmSans, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp)
    val small = TextStyle(fontFamily = DmSans, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp)
    val lyric = TextStyle(fontFamily = DmSans, fontWeight = FontWeight.SemiBold, fontSize = 23.sp, lineHeight = 30.sp, letterSpacing = (-0.01).em)
    /** Times, decibels and formats. Every digit is equally wide, so nothing jitters. */
    val mono = TextStyle(fontFamily = Mono, fontWeight = FontWeight.Normal, fontSize = 11.5.sp, lineHeight = 16.sp)
}

data class Accent(val color: Color, val ink: Color)

val LocalAccent = compositionLocalOf { Accent(Color(0xFF000000 or ArtColor.FALLBACK.toLong()), Ink.base) }
val LocalModel = staticCompositionLocalOf<LucyModel> { error("No model") }

val accent: Color @Composable get() = LocalAccent.current.color
/** The line being sung: the cover's colour, mixed with the text colour so that it stands out from a cover of the same colour. */
val sung: Color @Composable get() = lerp(Ink.text, LocalAccent.current.color, 0.45f)

/** The cover's colour glides everywhere at once: one animation at the root, read by every control. */
@Composable
fun LucyTheme(cover: Int, look: Look, fixed: Int?, content: @Composable () -> Unit) {
    val system = isSystemInDarkTheme()
    val light = look == Look.LIGHT || look == Look.SYSTEM && !system
    if (Ink.light != light) Ink.light = light
    val rgb = (fixed ?: cover).let { if (light) ArtColor.onLight(it) else it }
    val color by animateColorAsState(Color(0xFF000000 or rgb.toLong()), tween(900), label = "accent")
    val ink by animateColorAsState(Color(0xFF000000 or ArtColor.inkOn(rgb).toLong()), tween(900), label = "ink")
    MaterialTheme(
        colorScheme = (if (light) lightColorScheme() else darkColorScheme()).copy(
            primary = color, onPrimary = ink, background = Ink.base, onBackground = Ink.text, surface = Ink.surface, onSurface = Ink.text,
            surfaceContainerLow = Ink.surface, surfaceContainerHigh = Ink.raised, onSurfaceVariant = Ink.soft, outline = Ink.line, outlineVariant = Ink.line,
        ),
    ) { CompositionLocalProvider(LocalAccent provides Accent(color, ink), content = content) }
}
