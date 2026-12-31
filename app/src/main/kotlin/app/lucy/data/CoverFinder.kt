package app.lucy.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import app.lucy.core.Track
import app.lucy.core.VideoCandidate
import app.lucy.core.TrackKind
import app.lucy.core.coverName
import app.lucy.core.pickCover
import app.lucy.core.net.YouTubeMusic
import app.lucy.core.videoIdInName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.min

enum class CoverPhase { IDLE, LOOKING, NEEDS_WIFI, OFFLINE, TROUBLE, PAUSED, OFF }

data class CoverStatus(
    val phase: CoverPhase = CoverPhase.IDLE,
    val current: String = "",
    val left: Int = 0,
    val found: Int = 0,
    val missed: Int = 0,
    val hidden: Boolean = false,
)

val Track.lacksCover get() = kind == TrackKind.LOCAL && coverFile == null && coverUrl == null

/** Raise this when the search gets better, and every song without proper album art is looked up once more. */
private const val SEARCH = 2
private const val VIDEO = "yt-"
private const val MUSIC = "ytm-"

val Track.coverSearched get() = coverSearch >= SEARCH
private val Track.wantsCover get() = kind == TrackKind.LOCAL && !coverSearched

/** Puts a found cover on a song and remembers the one its file came with. */
fun Track.withCover(file: String?, url: String? = null): Track {
    val own = coverFile?.takeIf { !it.startsWith(VIDEO) && !it.startsWith(MUSIC) }
    return copy(coverFile = file, coverUrl = url, coverSearch = SEARCH, ownCover = ownCover ?: own)
}

/**
 * Gives songs from the phone their album cover from YouTube Music, or else their YouTube video's picture. One song at a time, whenever there
 * is something to do and a connection to do it with. Covers that came with the file are replaced when
 * YouTube Music has the song, and kept when it does not. Covers picked by hand are never touched.
 */
class CoverFinder(
    private val context: Context, private val library: Library, private val catalog: Catalog,
    private val settings: JsonStore<Settings>, importer: Importer, private val scope: CoroutineScope,
) {
    private enum class Net { NONE, METERED, FREE }
    private data class Session(val paused: Boolean = false, val failures: Int = 0, val skipped: Set<String> = emptySet())

    private val net = MutableStateFlow(Net.NONE)
    private val session = MutableStateFlow(Session())
    private val flow = MutableStateFlow(CoverStatus())
    val status: StateFlow<CoverStatus> = flow

    init {
        context.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = session.update { it.copy(failures = 0) }
            override fun onLost(network: Network) { net.value = Net.NONE }
            override fun onCapabilitiesChanged(network: Network, c: NetworkCapabilities) {
                net.value = if (c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) Net.FREE else Net.METERED
            }
        })
        val turns = combine(library.store.state, settings.state, net, session, importer.progress) { data, s, net, session, import ->
            val todo = data.tracks.filter { it.wantsCover && it.id !in session.skipped }
            val phase = when {
                !s.autoCovers -> CoverPhase.OFF
                todo.isEmpty() || import?.running == true -> CoverPhase.IDLE
                session.paused -> CoverPhase.PAUSED
                net == Net.NONE -> CoverPhase.OFFLINE
                net == Net.METERED && !s.coversOnMobile -> CoverPhase.NEEDS_WIFI
                session.failures >= MAX_FAILURES -> CoverPhase.TROUBLE
                else -> CoverPhase.LOOKING
            }
            show(phase, todo)
            todo.firstOrNull()?.takeIf { phase == CoverPhase.LOOKING }
        }
        scope.launch(Dispatchers.IO) {
            while (true) {
                val track = turns.first { it != null }!!
                try {
                    val file = find(track)
                    session.update { it.copy(failures = 0) }
                    library.change(track.id) { if (!it.wantsCover) it else if (file != null) it.withCover(file) else it.copy(coverSearch = SEARCH) }
                    // A song that keeps the cover it had is neither news nor a miss.
                    flow.update { if (file != null) it.copy(found = it.found + 1) else if (track.lacksCover) it.copy(missed = it.missed + 1) else it }
                    delay(PAUSE_MS)
                } catch (e: IOException) {
                    // An empty page can be a song nobody uploaded, or YouTube turning Lucy away. Try others before giving up.
                    session.update { it.copy(failures = it.failures + 1, skipped = if (e is NoVideosException) it.skipped + track.id else it.skipped) }
                    delay(PAUSE_MS * 3)
                }
            }
        }
    }

    private fun show(phase: CoverPhase, todo: List<Track>) = flow.update { s ->
        val fresh = phase != s.phase
        // The totals belong to one run, and a run starts when there is work after a quiet spell.
        val start = fresh && phase == CoverPhase.LOOKING && s.phase == CoverPhase.IDLE
        s.copy(phase = phase, current = todo.firstOrNull()?.title.orEmpty(), left = todo.size, hidden = s.hidden && !fresh, found = if (start) 0 else s.found, missed = if (start) 0 else s.missed)
    }

    fun pause() = session.update { it.copy(paused = true) }
    fun resume() { session.value = Session() }
    fun dismiss() = flow.update { it.copy(hidden = true) }

    fun lookAgain() {
        session.value = Session()
        library.store.update { d -> d.copy(tracks = d.tracks.map { if (it.lacksCover) it.copy(coverSearch = 0) else it }) }
    }

    /** A cover picked by hand. It replaces whatever the song had. */
    fun use(track: Track, videoId: String, art: String?, failed: () -> Unit) {
        scope.launch(Dispatchers.IO) {
            val file = try { if (art != null) saveArt(art) else save(videoId) } catch (_: IOException) { null }
            if (file == null) failed() else library.change(track.id) { it.withCover(file) }
        }
    }

    /** The saved cover's file name, or null when nothing is clearly this song. */
    private suspend fun find(track: Track): String? {
        val name = coverName(track)
        if (name != null) {
            val song = try {
                pickCover(catalog.songs(name, track.duration), name, track.duration, track.album)
            } catch (e: HttpException) {
                // Slow down when told to. Any other refusal still leaves the ordinary videos to try.
                if (e.status == 429 || !track.lacksCover) throw e else null
            }
            song?.art?.let { return saveArt(it) }
        }
        if (!track.lacksCover) return null
        val linked = library.store.value.links.firstOrNull { it.matchedTrackId == track.id && it.tombstone == null }?.videoId
        for (id in listOfNotNull(videoIdInName(track.fileName), linked)) save(id)?.let { return it }
        if (name == null) return null
        val video = pickCover(catalog.videos(name, track.duration, limit = 20, spareKey = true), name, track.duration) ?: return null
        return save(video.videoId)
    }

    /** Songs of one album share the address, so they share the file too. */
    private suspend fun saveArt(url: String): String {
        val target = File(library.covers, "$MUSIC${UUID.nameUUIDFromBytes(url.toByteArray())}.jpg")
        if (target.exists()) return target.name
        val raw = File(target.path + ".new")
        try {
            Http.download(url, raw) {}
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(raw.path, size)
            if (size.outWidth <= 0 || !raw.renameTo(target)) throw IOException("Could not store the cover")
            return target.name
        } finally {
            raw.delete()
        }
    }

    private suspend fun save(videoId: String): String? {
        val target = File(library.covers, "$VIDEO$videoId.jpg")
        if (target.exists()) return target.name
        val raw = File.createTempFile("cover", null, context.cacheDir)
        try {
            for (size in SIZES) {
                try {
                    Http.download(address(videoId, size), raw) {}
                } catch (e: HttpException) {
                    if (e.status == 404) continue else throw e
                }
                val square = BitmapFactory.decodeFile(raw.path)?.takeIf { it.width > PLACEHOLDER }?.let(::square) ?: continue
                val part = File(target.path + ".part")
                part.outputStream().use { square.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                if (!part.renameTo(target)) throw IOException("Could not store the cover")
                return target.name
            }
            return null
        } finally {
            raw.delete()
        }
    }

    /** The middle of the picture. 4:3 thumbnails carry black bars above and below, which are left out. */
    private fun square(b: Bitmap): Bitmap {
        val side = min(b.height, b.width * 9 / 16)
        return Bitmap.createBitmap(b, (b.width - side) / 2, (b.height - side) / 2, side, side)
    }

    companion object {
        private const val MAX_FAILURES = 3
        /** A breather between songs, so a big library does not look like an attack. */
        private const val PAUSE_MS = 1_500L
        private const val PLACEHOLDER = 120
        private val SIZES = listOf("maxresdefault", "sddefault", "hqdefault", "mqdefault")
        private fun address(videoId: String, size: String) = "https://i.ytimg.com/vi/$videoId/$size.jpg"
        /** Small and without black bars, for choosing from. */
        fun preview(c: VideoCandidate) = c.art?.let { YouTubeMusic.sized(it, 240) } ?: address(c.videoId, "mqdefault")
    }
}
