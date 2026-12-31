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
import app.lucy.core.cleanTitle
import app.lucy.core.coverName
import app.lucy.core.fold
import app.lucy.core.findSong
import app.lucy.core.namesFromFile
import app.lucy.core.pickCover
import app.lucy.core.pickUpload
import app.lucy.core.uploadName
import app.lucy.core.SongName
import app.lucy.core.rightNames
import app.lucy.core.net.YouTubeMusic
import app.lucy.core.videoIdInName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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

enum class Net { NONE, METERED, FREE }
enum class CoverPhase { IDLE, LOOKING, NEEDS_WIFI, OFFLINE, TROUBLE, PAUSED, OFF }

data class CoverStatus(
    val phase: CoverPhase = CoverPhase.IDLE,
    val current: String = "",
    val left: Int = 0,
    val found: Int = 0,
    val missed: Int = 0,
    val hidden: Boolean = false,
    /** Set while Lucy keeps quiet because YouTube refused to answer. */
    val refusal: Pace.Refusal? = null,
)

val Track.lacksCover get() = kind == TrackKind.LOCAL && coverFile == null && coverUrl == null

/** Raise this when the search gets better, and every song without proper album art is looked up once more. */
private const val SEARCH = 5
/** Added to the generation of a cover chosen by hand. It is never replaced, but the names are still checked. */
internal const val PICKED = 1000
private const val VIDEO = "yt-"
private const val MUSIC = "ytm-"

val Track.coverSearched get() = coverSearch >= SEARCH
internal val Track.wantsLook get() = kind == TrackKind.LOCAL && coverSearch % PICKED < SEARCH
private val Track.nobody get() = fold(artist) == "unknown artist"
/** Version 1.4 already dealt with some covers. What it found, or what was picked by hand then, stays. Only the names are checked. */
private val Track.coverIsOpen get() = coverSearch < PICKED && (coverSearch < 2 || lacksCover || coverUrl == null && ownCover == null && coverFile?.startsWith("yt") == false)

/** Puts a found cover on a song and remembers the one its file came with. */
fun Track.withCover(file: String?, url: String? = null): Track {
    val own = coverFile?.takeIf { !it.startsWith(VIDEO) && !it.startsWith(MUSIC) }
    return copy(coverFile = file, coverUrl = url, coverSearch = PICKED, ownCover = ownCover ?: own)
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
    private data class Session(val paused: Boolean = false, val failures: Int = 0, val skipped: Set<String> = emptySet(), val videoFailures: Int = 0, val later: Set<String> = emptySet(),
        /** Turns that came to nothing. Such songs go to the back, or a few stubborn ones would keep all others from ever getting a turn. */
        val tries: Map<String, Int> = emptyMap()) {
        fun missed(id: String) = copy(tries = tries + (id to (tries[id] ?: 0) + 1))
    }
    /** YouTube's ordinary search refused. YouTube Music may still be answering. */
    private class VideoTrouble(cause: IOException) : IOException(cause)
    /** YouTube Music does not have it. The slow search through ordinary videos waits until every song had its first turn. */
    private class NeedsVideo : IOException()

    private val connection = MutableStateFlow(Net.NONE)
    val net: StateFlow<Net> = connection
    private val session = MutableStateFlow(Session())
    private val flow = MutableStateFlow(CoverStatus())
    val status: StateFlow<CoverStatus> = flow

    init {
        context.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = retry()
            override fun onLost(network: Network) { connection.value = Net.NONE }
            override fun onCapabilitiesChanged(network: Network, c: NetworkCapabilities) {
                connection.value = if (c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) Net.FREE else Net.METERED
            }
        })
        val turns = combine(library.store.state, settings.state, net, session, combine(importer.progress, Http.youtube.waiting, ::Pair)) { data, s, net, session, (import, refusal) ->
            val todo = inOrder(data.tracks, session)
            val phase = when {
                !s.autoCovers -> CoverPhase.OFF
                todo.isEmpty() || import?.running == true -> CoverPhase.IDLE
                session.paused -> CoverPhase.PAUSED
                net == Net.NONE -> CoverPhase.OFFLINE
                net == Net.METERED && !s.coversOnMobile -> CoverPhase.NEEDS_WIFI
                refusal != null || session.failures >= MAX_FAILURES -> CoverPhase.TROUBLE
                else -> CoverPhase.LOOKING
            }
            show(phase, todo, refusal)
            if (phase == CoverPhase.LOOKING) todo.take(if (Http.youtube.careful) 1 else AT_ONCE) else emptyList()
        }
        scope.launch(Dispatchers.IO + Patient) {
            while (true) {
                val batch = turns.first { it.isNotEmpty() }
                val answered = coroutineScope { batch.map { async { look(it) } }.awaitAll() }.filterNotNull()
                if (answered.isEmpty()) continue
                // One bad answer is about that song. Only when all fail is YouTube, or the connection, in trouble.
                session.update { it.copy(failures = if (answered.any { ok -> ok }) 0 else it.failures + 1) }
                delay(PAUSE_MS)
            }
        }
        scope.launch {
            var wait = RETRY_MS
            flow.map { it.phase }.distinctUntilChanged().collectLatest { phase ->
                if (phase != CoverPhase.TROUBLE) return@collectLatest
                delay(wait)
                wait = min(wait * 2, 8 * RETRY_MS)
                retry()
            }
        }
    }

    /** Deals with one song. False when nobody answered, null when YouTube wants to be left alone, which is not about the song. */
    private suspend fun look(track: Track): Boolean? {
        try {
            val file = find(track)
            library.change(track.id) {
                if (!it.wantsLook) return@change it
                (if (file != null) it.withCover(file) else it).copy(coverSearch = it.coverSearch / PICKED * PICKED + SEARCH)
            }
            // A song that keeps the cover it had is neither news nor a miss.
            flow.update { if (file != null) it.copy(found = it.found + 1) else if (track.lacksCover) it.copy(missed = it.missed + 1) else it }
        } catch (_: NeedsVideo) {
            session.update { it.copy(later = it.later + track.id) }
        } catch (_: SlowDown) {
            session.update { it.missed(track.id) }
            return null
        } catch (_: VideoTrouble) {
            // Only this song has to wait. The rest may well be on YouTube Music.
            session.update { it.missed(track.id).copy(videoFailures = it.videoFailures + 1, skipped = it.skipped + track.id) }
        } catch (_: IOException) {
            session.update { it.missed(track.id).copy(skipped = it.skipped + track.id) }
            return false
        } catch (_: IllegalArgumentException) {
            // Not the JSON it used to be.
            session.update { it.missed(track.id).copy(skipped = it.skipped + track.id) }
            return false
        }
        return true
    }

    /** What looks most wrong in the library comes first: one title under several artists, which is often the singer's name, then no artist, then no cover. */
    private fun inOrder(tracks: List<Track>, session: Session): List<Track> {
        val todo = tracks.filter { it.wantsLook && it.id !in session.skipped }
        if (todo.size < 2) return todo
        val shared = tracks.filter { it.kind == TrackKind.LOCAL }.groupBy { fold(cleanTitle(it.title)) }.filterValues { same -> same.distinctBy { fold(it.artist) }.size > 1 }.values.flatten().mapTo(HashSet()) { it.id }
        return todo.sortedBy { if (it.id in session.tries) 5 + session.tries.getValue(it.id) else if (it.id in session.later) 4 else if (it.id in shared) 0 else if (it.nobody) 1 else if (it.lacksCover) 2 else 3 }
    }

    private fun show(phase: CoverPhase, todo: List<Track>, refusal: Pace.Refusal?) = flow.update { s ->
        val fresh = phase != s.phase
        // The totals belong to one run, and a run starts when there is work after a quiet spell.
        val start = fresh && phase == CoverPhase.LOOKING && s.phase == CoverPhase.IDLE
        s.copy(phase = phase, refusal = refusal, current = todo.firstOrNull()?.title.orEmpty(), left = todo.size, hidden = s.hidden && !fresh, found = if (start) 0 else s.found, missed = if (start) 0 else s.missed)
    }

    /** Another chance for the songs that failed. A search the user stopped stays stopped. */
    fun retry() = session.update { it.copy(failures = 0, skipped = emptySet(), videoFailures = 0) }
    fun pause() = session.update { it.copy(paused = true) }
    /** At the user's wish. What was learned about stubborn songs stays, or they would be first in line again. */
    fun resume() {
        Http.youtube.tryNow()
        session.update { Session(tries = it.tries, later = it.later) }
    }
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

    private fun rename(track: Track, names: SongName) = library.change(track.id) {
        if (it.namesByHand) it else it.copy(title = names.title, artist = names.artist, lyricSearch = if (it.hasLyrics) it.lyricSearch else 0)
    }

    /** Puts the names right and returns the saved cover's file name, or null when no song is clearly this one. */
    private suspend fun find(track: Track): String? {
        val seen = LinkedHashMap<String, VideoCandidate>()
        val song = try {
            findSong(track, seen) { catalog.songs(it, track.duration) }
        } catch (e: HttpException) {
            // This still leaves the ordinary videos to try.
            if (!track.lacksCover) throw e else null
        }
        // Before the cover, because looking for that can fail.
        (if (song != null) rightNames(track, song) else namesFromFile(track, seen.values))?.let { rename(track, it) }
        if (!track.coverIsOpen) return null
        return song?.art?.let { saveArt(it) } ?: if (!track.lacksCover) null else if (track.id !in session.value.later) throw NeedsVideo() else try { findVideo(track) } catch (e: SlowDown) { throw e } catch (e: IOException) { throw VideoTrouble(e) }
    }

    private suspend fun findVideo(track: Track): String? {
        val linked = library.store.value.links.firstOrNull { it.matchedTrackId == track.id && it.tombstone == null }?.videoId
        for (id in listOfNotNull(videoIdInName(track.fileName), linked)) save(id)?.let { return it }
        val name = coverName(track) ?: return null
        if (session.value.videoFailures >= MAX_FAILURES) throw IOException("YouTube is not answering")
        // Most files without tags were made from a video that is still there under the same name.
        val upload = try { pickUpload(catalog.videos(uploadName(track), track.duration, limit = 20, spareKey = true), track) } catch (_: NoVideosException) { null }
        upload?.let { return save(it.videoId) }
        val video = pickCover(catalog.videos(name, track.duration, limit = 20, spareKey = true), name, track.duration) ?: return null
        return save(video.videoId)
    }

    /** Songs of one album share the address, so they share the file too. */
    private suspend fun saveArt(url: String): String {
        val target = File(library.covers, "$MUSIC${UUID.nameUUIDFromBytes(url.toByteArray())}.jpg")
        if (target.exists()) return target.name
        // Two songs of one album can be here at the same time.
        val raw = File.createTempFile("art", null, library.covers)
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
        /** One at a time takes many minutes for a big library. */
        private const val AT_ONCE = 4
        /** A breather between songs, so a big library does not look like an attack. */
        private const val PAUSE_MS = 600L
        private const val RETRY_MS = 5 * 60_000L
        private const val PLACEHOLDER = 120
        private val SIZES = listOf("maxresdefault", "sddefault", "hqdefault", "mqdefault")
        private fun address(videoId: String, size: String) = "https://i.ytimg.com/vi/$videoId/$size.jpg"
        /** Small and without black bars, for choosing from. */
        fun preview(c: VideoCandidate) = c.art?.let { YouTubeMusic.sized(it, 240) } ?: address(c.videoId, "mqdefault")
    }
}
