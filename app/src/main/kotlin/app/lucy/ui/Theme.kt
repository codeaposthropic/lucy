package app.lucy.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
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

object Ink {
    val base = Color(0xFF050507)
    val surface = Color(0xFF0F0F13)
    val raised = Color(0xFF19191F)
    val line = Color(0xFF26262E)
    val text = Color(0xFFF3F2EF)
    val soft = Color(0xFFABAAB2)
    val faint = Color(0xFF7F7E89)
}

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

/** The cover's colour glides everywhere at once: one animation at the root, read by every control. */
@Composable
fun LucyTheme(rgb: Int, content: @Composable () -> Unit) {
    val color by animateColorAsState(Color(0xFF000000 or rgb.toLong()), tween(900), label = "accent")
    val ink by animateColorAsState(Color(0xFF000000 or ArtColor.inkOn(rgb).toLong()), tween(900), label = "ink")
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = color, onPrimary = ink, background = Ink.base, onBackground = Ink.text, surface = Ink.surface, onSurface = Ink.text,
            surfaceContainerLow = Ink.surface, surfaceContainerHigh = Ink.raised, onSurfaceVariant = Ink.soft, outline = Ink.line, outlineVariant = Ink.line,
        ),
    ) { CompositionLocalProvider(LocalAccent provides Accent(color, ink), content = content) }
}
