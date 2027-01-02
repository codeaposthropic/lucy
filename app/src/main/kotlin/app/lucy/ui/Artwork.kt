package app.lucy.ui

import android.content.Context
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.lucy.core.ArtColor
import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.core.dsp.DemoSynth
import app.lucy.data.Library
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object Artwork {
    fun hue(t: Track): Double = if (t.kind == TrackKind.DEMO) DemoSynth.hue(t.id).toDouble() else ((t.album.ifEmpty { t.title } + t.artist).hashCode() and 0xFFFF) % 360.0
    fun drawn(t: Track) = ArtColor.fromHsl(hue(t), 0.45, 0.62)

    suspend fun bitmap(context: Context, library: Library, track: Track, size: Int) =
        library.artwork(track)?.let {
            (SingletonImageLoader.get(context).execute(ImageRequest.Builder(context).data(it).size(size).allowHardware(false).build()) as? SuccessResult)?.image?.toBitmap()
        }

    suspend fun accent(context: Context, library: Library, track: Track): Int {
        val b = bitmap(context, library, track, 48) ?: return ArtColor.clamp(drawn(track))
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        return ArtColor.clamp(ArtColor.extract(px) ?: drawn(track))
    }

    /**
     * Six pixels across, in colours that text can be read on. Stretched to a whole screen it is a soft blend of
     * the cover's colours, on every Android version.
     */
    suspend fun tiny(context: Context, library: Library, track: Track, light: Boolean): ImageBitmap? = withContext(Dispatchers.IO) {
        bitmap(context, library, track, 48)?.let { b ->
            val px = IntArray(36)
            android.graphics.Bitmap.createScaledBitmap(b, 6, 6, true).getPixels(px, 0, 6, 0, 0, 6, 6)
            for (i in px.indices) px[i] = 0xFF000000.toInt() or ArtColor.backdrop(px[i] and 0xFFFFFF, light)
            android.graphics.Bitmap.createBitmap(px, 6, 6, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap()
        }
    }
}

/** Square cover. While loading, offline, missing or broken it shows the drawn sleeve, never a gap. */
@Composable
fun Cover(track: Track?, modifier: Modifier = Modifier, corner: Dp = 8.dp) {
    val model = LocalModel.current
    Box(modifier.aspectRatio(1f).clip(RoundedCornerShape(corner)).background(Ink.raised)) {
        if (track == null) return@Box
        Sleeve(track)
        val art = remember(track.coverFile, track.coverUrl) { model.library.artwork(track) }
        if (art != null) AsyncImage(art, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    }
}

/** Grooves on a tinted sleeve, unique to each album. */
@Composable
private fun Sleeve(track: Track) {
    val hue = remember(track.id) { Artwork.hue(track) }
    val a = Color(0xFF000000 or ArtColor.fromHsl(hue, 0.35, 0.24).toLong())
    val b = Color(0xFF000000 or ArtColor.fromHsl((hue + 30) % 360, 0.4, 0.10).toLong())
    val line = Color(0xFF000000 or ArtColor.fromHsl(hue, 0.5, 0.66).toLong())
    Canvas(Modifier.fillMaxSize()) {
        drawRect(Brush.linearGradient(listOf(a, b)))
        val center = Offset(size.width * (0.35f + (hue % 50).toFloat() / 100), size.height * 0.72f)
        for (i in 1..9) drawCircle(line.copy(alpha = 0.5f - i * 0.045f), size.width * 0.085f * i, center, style = Stroke(size.width * 0.006f))
        drawCircle(line, size.width * 0.03f, center)
    }
}

/** The cover's own colours, quiet enough that lyrics in any colour stay readable on them. */
@Composable
fun Backdrop(track: Track?, modifier: Modifier = Modifier) {
    val model = LocalModel.current
    val context = LocalContext.current
    val light = Ink.light
    val image by produceState<ImageBitmap?>(null, track?.id, track?.coverFile, track?.coverUrl, light) {
        value = track?.let { Artwork.tiny(context, model.library, it, light) }
    }
    val fallback = track?.let { Color(0xFF000000 or ArtColor.backdrop(Artwork.drawn(it), light).toLong()) } ?: Ink.base
    Box(modifier.background(Ink.base)) {
        Crossfade(image, animationSpec = tween(900), label = "backdrop") { shown ->
            if (shown != null) Image(shown, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = FilterQuality.High)
            else Box(Modifier.fillMaxSize().background(fallback))
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Transparent, 0.45f to Ink.base.copy(alpha = 0.3f), 1f to Ink.base.copy(alpha = 0.9f))))
    }
}
