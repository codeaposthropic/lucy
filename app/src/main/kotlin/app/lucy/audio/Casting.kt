@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.lucy.audio

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.DefaultMediaItemConverter
import androidx.media3.cast.MediaItemConverter
import androidx.media3.common.MediaItem
import androidx.mediarouter.media.MediaControlIntent
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import app.lucy.LucyApp
import app.lucy.core.Track
import app.lucy.core.TrackKind
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.MediaQueueItem
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.BufferedOutputStream
import java.net.Inet4Address
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.Executors

/** Google's player on the TV or speaker is used as it is, so nothing has to be registered. */
class CastSetup : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions = CastOptions.Builder().setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
        .setStopReceiverApplicationWhenEndingSession(true).build()
    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}

data class CastDevice(val id: String, val name: String, val note: String)

/** Finds TVs and speakers on the Wi-Fi. Phones without Google's services simply find none. */
class Casting(private val app: LucyApp) {
    val devices = MutableStateFlow<List<CastDevice>>(emptyList())
    /** Name of the device that is playing. */
    val playingOn = MutableStateFlow<String?>(null)
    val possible by lazy { GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(app) == ConnectionResult.SUCCESS }
    private var context: CastContext? = null
    private var router: MediaRouter? = null
    private val waiting = ArrayList<(CastContext) -> Unit>()
    private val selector = MediaRouteSelector.Builder().addControlCategory(CastMediaControlIntent.categoryForCast(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)).build()
    val server = TrackServer(app)

    private val callback = object : MediaRouter.Callback() {
        override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = list(router)
        override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = list(router)
        override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = list(router)
        override fun onRouteSelected(router: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) = list(router)
        override fun onRouteUnselected(router: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) = list(router)
    }

    private fun list(r: MediaRouter) {
        devices.value = r.routes.filter { it.isEnabled && !it.isDefault && it.matchesSelector(selector) }.map { CastDevice(it.id, it.name, it.description.orEmpty()) }
    }

    /** Runs [then] once Google's part is ready, and never when it is missing. */
    fun whenReady(then: (CastContext) -> Unit) {
        context?.let { return then(it) }
        if (!possible) return
        waiting += then
        if (waiting.size > 1) return
        try {
            CastContext.getSharedInstance(app, Executors.newSingleThreadExecutor()).addOnSuccessListener(ContextCompat.getMainExecutor(app)) { c -> context = c; waiting.toList().also { waiting.clear() }.forEach { it(c) } }
                .addOnFailureListener(ContextCompat.getMainExecutor(app)) { Log.w("Lucy", "No casting on this phone", it); waiting.clear() }
        } catch (e: RuntimeException) { Log.w("Lucy", "No casting on this phone", e); waiting.clear() }
    }

    /** Looking costs battery, so only while the list is open. */
    fun search(on: Boolean) {
        if (!on) { router?.removeCallback(callback); return }
        whenReady {
            val r = router ?: MediaRouter.getInstance(app).also { router = it }
            r.addCallback(selector, callback, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN or MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY)
            list(r)
        }
    }

    fun connect(id: String) { router?.routes?.firstOrNull { it.id == id }?.select() }
    fun disconnect() { context?.sessionManager?.endCurrentSession(true) }

    fun player(c: CastContext) = CastPlayer(c, object : MediaItemConverter {
        private val usual = DefaultMediaItemConverter()
        override fun toMediaQueueItem(item: MediaItem): MediaQueueItem {
            val track = app.library.find(item.mediaId)
            val uri = item.localConfiguration?.uri
            val art = item.mediaMetadata.artworkUri
            val meta = item.mediaMetadata.buildUpon().setArtworkUri(if (art?.scheme == "file") server.cover(art.lastPathSegment.orEmpty()) else art).build()
            val out = item.buildUpon().setMediaMetadata(meta).setMimeType(track?.let(::castType) ?: "audio/mpeg")
            if (uri != null && (uri.scheme == "content" || uri.scheme == "file")) out.setUri(server.track(item.mediaId))
            return usual.toMediaQueueItem(out.build())
        }
        override fun toMediaItem(item: MediaQueueItem): MediaItem = usual.toMediaItem(item)
    })
}

/** What Google's player can decode. Apple Lossless and AIFF are not in it. */
fun castType(t: Track): String? = when {
    t.kind == TrackKind.DEMO -> "audio/wav"
    t.kind == TrackKind.REMOTE -> "audio/mpeg"
    else -> when (t.codec.uppercase()) { "FLAC" -> "audio/flac"; "MP3" -> "audio/mpeg"; "AAC" -> "audio/mp4"; "WAV" -> "audio/wav"; "OPUS", "OGG", "VORBIS" -> "audio/ogg"; else -> null }
}

/**
 * Hands songs to the TV over the Wi-Fi, because it can't read files on the phone. Runs only while casting. Every address
 * holds a secret that is new each time, so others on the network can't guess it, and only covers and songs of the library are given out.
 */
class TrackServer(private val app: LucyApp) {
    private var socket: ServerSocket? = null
    private var secret = ""
    private var pool = Executors.newCachedThreadPool()

    private fun address(): String? {
        val net = app.getSystemService(ConnectivityManager::class.java)
        return net.getLinkProperties(net.activeNetwork ?: return null)?.linkAddresses?.map { it.address }?.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
    }

    private fun base(): String { start(); return "http://${address() ?: "127.0.0.1"}:${socket!!.localPort}/$secret" }
    fun track(id: String): Uri = Uri.parse("${base()}/t/${Uri.encode(id)}")
    fun cover(name: String): Uri = Uri.parse("${base()}/c/${Uri.encode(name)}")

    @Synchronized fun start() {
        if (socket != null) return
        secret = UUID.randomUUID().toString().replace("-", "")
        val s = ServerSocket(0)
        socket = s
        pool = Executors.newCachedThreadPool()
        pool.execute { while (!s.isClosed) { val c = try { s.accept() } catch (_: java.io.IOException) { break }; try { pool.execute { c.use(::answer) } } catch (_: java.util.concurrent.RejectedExecutionException) { c.close() } } }
    }

    @Synchronized fun stop() { socket?.close(); socket = null; pool.shutdownNow() }

    private fun answer(c: Socket) {
        try {
            c.soTimeout = 15_000
            val input = c.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val (method, path) = (input.readLine() ?: return).split(' ').let { it[0] to it.getOrElse(1) { "" } }
            var range: String? = null
            while (true) { val l = input.readLine() ?: break; if (l.isEmpty()) break; if (l.startsWith("range:", true)) range = l.substringAfter(':').trim() }
            val out = BufferedOutputStream(c.getOutputStream())
            fun head(status: String, vararg h: String) { out.write(("HTTP/1.1 $status\r\nConnection: close\r\nAccess-Control-Allow-Origin: *\r\nAccept-Ranges: bytes\r\n" + h.joinToString("") { "$it\r\n" } + "\r\n").toByteArray()) }
            val parts = path.trim('/').split('/')
            val name = Uri.decode(parts.getOrElse(2) { "" })
            if (parts.size != 3 || parts[0] != secret || method !in setOf("GET", "HEAD")) { head("404 Not Found", "Content-Length: 0"); return out.flush() }
            val song = if (parts[1] == "t") app.library.find(name) else null
            val uri = when {
                song != null -> app.library.source(song, false)
                parts[1] == "c" && Regex("[A-Za-z0-9._-]+").matches(name) -> Uri.fromFile(java.io.File(app.library.covers, name))
                else -> null
            }
            val file = uri?.let { try { app.contentResolver.openAssetFileDescriptor(it, "r") } catch (_: Exception) { null } }
            if (file == null) { head("404 Not Found", "Content-Length: 0"); return out.flush() }
            file.use {
                val size = it.length
                val (from, to) = byteRange(range, size) ?: run { head("416 Range Not Satisfiable", "Content-Range: bytes */$size", "Content-Length: 0"); return out.flush() }
                val type = if (song != null) castType(song) ?: "application/octet-stream" else "image/jpeg"
                if (range == null) head("200 OK", "Content-Type: $type", "Content-Length: $size") else head("206 Partial Content", "Content-Type: $type", "Content-Length: ${to - from + 1}", "Content-Range: bytes $from-$to/$size")
                if (method == "GET") it.createInputStream().use { s ->
                    var skip = from
                    while (skip > 0) { val n = s.skip(skip); if (n <= 0) break; skip -= n }
                    val buffer = ByteArray(65_536)
                    var left = to - from + 1
                    while (left > 0) { val n = s.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt()); if (n < 0) break; out.write(buffer, 0, n); left -= n }
                }
                out.flush()
            }
        } catch (_: java.io.IOException) {
            // The TV hung up, which it does at every jump.
        }
    }
}

/** First and last byte asked for, or null when the file has none of them. */
fun byteRange(header: String?, size: Long): Pair<Long, Long>? {
    if (header == null) return 0L to size - 1
    val m = Regex("""bytes=(\d*)-(\d*)""").find(header) ?: return 0L to size - 1
    val a = m.groupValues[1].toLongOrNull()
    val b = m.groupValues[2].toLongOrNull()
    val from = a ?: (size - (b ?: return 0L to size - 1)).coerceAtLeast(0)
    val to = if (a == null) size - 1 else minOf(b ?: (size - 1), size - 1)
    return if (from > to) null else from to to
}
