package app.lucy.data

import android.content.Context
import android.net.Uri
import app.lucy.core.Playlist
import app.lucy.core.RemovedSong
import app.lucy.core.SmartPlaylist
import app.lucy.core.SyncLink
import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.core.dsp.DemoSynth
import app.lucy.core.isMissing
import app.lucy.core.moved
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.Serializable
import java.io.File
import java.util.UUID

@Serializable
data class LibraryData(
    val tracks: List<Track> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val links: List<SyncLink> = emptyList(),
    /** Catalogue songs that were played or queued without being saved. */
    val passing: List<Track> = emptyList(),
    val demoLikes: Set<String> = emptySet(),
    /** Duplicates that were taken out, newest first. */
    val removed: List<RemovedSong> = emptyList(),
    /** Songs brought back from [removed]. They are never taken out again. */
    val apart: Set<String> = emptySet(),
    /** Pairs with the same names that turned out to be different recordings. */
    val different: Set<String> = emptySet(),
    /** Ids of songs from the phone that were taken out of the library. They never come back by themselves. */
    val forgotten: Set<String> = emptySet(),
    val smart: List<SmartPlaylist> = emptyList(),
    /** Playlists, albums and artists kept at the top of Home, newest last. See [Pin]. */
    val pins: List<Pin> = emptyList(),
)

@Serializable
enum class PinKind { PLAYLIST, SMART, ALBUM, ARTIST }
@Serializable
data class Pin(val kind: PinKind, val key: String)

/** Points songs without a file to the ones in [found] (id to address), for example after a restore on a new phone, and fills in folders. */
fun LibraryData.relinked(found: Map<String, String>, folders: Map<String, String> = emptyMap()): LibraryData {
    fun List<Track>.linked() = map { t ->
        val uri = if (t.isMissing) found[t.id] else null
        val folder = if (t.folder == null) folders[t.id] else null
        if (uri == null && folder == null) t else t.copy(uri = uri ?: t.uri, folder = folder ?: t.folder)
    }
    val next = copy(tracks = tracks.linked(), removed = removed.map { r -> if (r.track.isMissing) found[r.track.id]?.let { r.copy(track = r.track.copy(uri = it)) } ?: r else r })
    return if (next == this) this else next
}

class Library(context: Context, scope: CoroutineScope) {
    private val files = context.filesDir
    val covers = File(files, "covers").apply { mkdirs() }
    val lyrics = File(files, "lyrics").apply { mkdirs() }
    val offline = File(files, "offline").apply { mkdirs() }
    private val demos = File(files, "demos").apply { mkdirs() }
    val store = JsonStore(File(files, "library.json"), LibraryData.serializer(), LibraryData(), scope)
    private val demoTracks = DemoSynth.tracks()

    // The index is rebuilt only when the data object changes.
    @Volatile private var indexed: Pair<LibraryData, Map<String, Track>>? = null

    fun demoTracks(data: LibraryData = store.value) = demoTracks.map { it.copy(liked = it.id in data.demoLikes) }

    /** A song by its id. The id of a removed duplicate, for example in the queue, leads to the copy that was kept. */
    fun find(id: String): Track? {
        val data = store.value
        val cached = indexed
        val map = if (cached?.first === data) cached.second else {
            (data.passing + demoTracks(data) + data.tracks).associateBy { it.id }.let { all ->
                all + data.removed.filter { it.track.id !in all }.mapNotNull { r -> all[r.keptId]?.let { r.track.id to it } }
            }.also { indexed = data to it }
        }
        return map[id]
    }

    fun isSaved(id: String) = store.value.tracks.any { it.id == id }

    fun save(track: Track) = store.update { d ->
        if (d.tracks.any { it.id == track.id }) d else d.copy(tracks = d.tracks + track.copy(addedAt = System.currentTimeMillis()), passing = d.passing.filter { it.id != track.id }, forgotten = d.forgotten - track.id, removed = d.removed.filter { it.track.id != track.id })
    }

    /** Remembers catalogue songs so the queue can show them after a restart. */
    fun remember(tracks: List<Track>) = store.update { d ->
        val known = d.tracks.mapTo(HashSet()) { it.id }
        val fresh = tracks.filter { it.kind == TrackKind.REMOTE && it.id !in known }
        val ids = fresh.mapTo(HashSet()) { it.id }
        if (fresh.isEmpty()) d else d.copy(passing = (d.passing.filter { it.id !in ids } + fresh).takeLast(400))
    }

    fun change(id: String, edit: (Track) -> Track) = store.update { d ->
        fun List<Track>.edited() = if (none { it.id == id }) this else map { if (it.id == id) edit(it) else it }
        d.copy(tracks = d.tracks.edited(), passing = d.passing.edited())
    }

    fun toggleLike(track: Track) {
        if (track.kind == TrackKind.DEMO) return store.update { it.copy(demoLikes = if (track.id in it.demoLikes) it.demoLikes - track.id else it.demoLikes + track.id) }
        if (!isSaved(track.id)) save(track.copy(liked = true)) else change(track.id) { it.copy(liked = !it.liked) }
    }

    /** Forgets a track. Music files on the phone are never touched; only Lucy's own offline copies are. */
    fun remove(track: Track) {
        store.update { d ->
            d.copy(
                tracks = d.tracks.filter { it.id != track.id },
                playlists = d.playlists.map { it.copy(trackIds = it.trackIds - track.id) },
                forgotten = if (track.kind == TrackKind.LOCAL) d.forgotten + track.id else d.forgotten,
            )
        }
        lyrics.listFiles { f -> f.name.startsWith("${track.id}.") }?.forEach { it.delete() }
        File(offline, "${track.id}.mp3").delete()
        for (c in listOfNotNull(track.coverFile, track.ownCover)) if (store.value.let { d -> d.tracks + d.removed.map { it.track } }.none { it.coverFile == c || it.ownCover == c }) File(covers, c).delete()
    }

    fun createPlaylist(name: String, ids: List<String> = emptyList()): Playlist {
        val p = Playlist(UUID.randomUUID().toString(), name.trim().ifEmpty { "Playlist" }, ids, System.currentTimeMillis())
        store.update { it.copy(playlists = it.playlists + p) }
        return p
    }
    fun saveSmart(p: SmartPlaylist) = store.update { d -> d.copy(smart = if (d.smart.any { it.id == p.id }) d.smart.map { if (it.id == p.id) p else it } else d.smart + p) }
    fun deleteSmart(id: String) = store.update { d -> d.copy(smart = d.smart.filter { it.id != id }, pins = d.pins.filter { it.key != id }) }
    fun togglePin(pin: Pin) = store.update { d -> d.copy(pins = if (pin in d.pins) d.pins - pin else d.pins + pin) }

    /** Changes many songs at once, and looks for their covers and lyrics again when the names changed. */
    fun edit(ids: Set<String>, change: (Track) -> Track) = store.update { d ->
        d.copy(tracks = d.tracks.map { t ->
            if (t.id !in ids) t else change(t).let { n ->
                if (n.title == t.title && n.artist == t.artist) n
                else n.copy(namesByHand = true, coverSearch = if (n.lacksCover) 0 else n.coverSearch, lyricSearch = if (n.hasLyrics) n.lyricSearch else 0)
            }
        })
    }

    private fun playlist(id: String, edit: (Playlist) -> Playlist) = store.update { d -> d.copy(playlists = d.playlists.map { if (it.id == id) edit(it) else it }) }
    fun rename(id: String, name: String) { if (name.isNotBlank()) playlist(id) { it.copy(name = name.trim()) } }
    fun deletePlaylist(id: String) = store.update { d -> d.copy(playlists = d.playlists.filter { it.id != id }, pins = d.pins.filter { it.key != id }) }
    fun addTo(id: String, tracks: List<Track>) {
        tracks.filter { it.kind == TrackKind.REMOTE }.forEach(::save)
        playlist(id) { p -> p.copy(trackIds = p.trackIds + tracks.map { it.id }.filter { it !in p.trackIds }) }
    }
    fun removeFrom(id: String, trackId: String) = playlist(id) { it.copy(trackIds = it.trackIds - trackId) }
    fun reorder(id: String, from: Int, to: Int) = playlist(id) { it.copy(trackIds = it.trackIds.moved(from, to)) }

    /** What Lucy's own engine should open for a track: the file, the stream, or the 30 second clip. */
    fun source(track: Track, clip: Boolean): Uri? = when {
        clip -> track.previewUrl?.let(Uri::parse)
        track.kind == TrackKind.DEMO -> Uri.fromFile(demoFile(track.id))
        track.uri != null -> Uri.parse(track.uri)
        track.streamUrl != null -> Uri.parse(track.streamUrl)
        else -> track.previewUrl?.let(Uri::parse)
    }

    fun demoFile(id: String) = File(demos, "$id.wav")

    /** Renders a demo song the first time it is needed. Call off the main thread. */
    @Synchronized fun ensureDemo(id: String) {
        val target = demoFile(id)
        if (target.length() > 44) return
        val part = File(demos, "$id.part")
        part.outputStream().buffered().use { DemoSynth.writeWav(DemoSynth.render(id), it) }
        check(part.renameTo(target)) { "Could not store the demo song" }
    }

    /** Anything Coil can load, or null for the drawn fallback. */
    fun artwork(track: Track): Any? = track.coverFile?.let { File(covers, it) }?.takeIf { it.exists() } ?: track.coverUrl
    fun artworkUri(track: Track): Uri? = when (val a = artwork(track)) { is File -> Uri.fromFile(a); is String -> Uri.parse(a); else -> null }
}
