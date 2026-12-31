package app.lucy.data

import android.Manifest
import android.app.PendingIntent
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import app.lucy.audio.PcmReader
import app.lucy.core.Duplicate
import app.lucy.core.FileFate
import app.lucy.core.LoudnessShape
import app.lucy.core.RemovedSong
import app.lucy.core.Track
import app.lucy.core.findDuplicates
import app.lucy.core.pairKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.abs

/** The library without [d]'s extra copy. The kept one takes over its like, its places in playlists and a cover it lacks. */
fun LibraryData.without(d: Duplicate, now: Long): LibraryData {
    val keep = tracks.firstOrNull { it.id == d.keep.id } ?: return this
    val drop = tracks.firstOrNull { it.id == d.drop.id } ?: return this
    if (keep.id == drop.id) return this
    val better = drop.coverFile != null && (keep.coverFile == null && keep.coverUrl == null || drop.coverSearch >= PICKED && keep.coverSearch < PICKED)
    val names = if (drop.namesByHand && !keep.namesByHand) drop else keep
    val merged = keep.copy(
        title = names.title, artist = names.artist, namesByHand = names.namesByHand,
        liked = keep.liked || drop.liked,
        addedAt = minOf(keep.addedAt, drop.addedAt),
        coverFile = if (better) drop.coverFile else keep.coverFile,
        coverUrl = if (better) drop.coverUrl else keep.coverUrl,
        ownCover = if (better) keep.ownCover ?: keep.coverFile else keep.ownCover,
        coverSearch = if (better && drop.coverSearch >= PICKED) drop.coverSearch / PICKED * PICKED + keep.coverSearch % PICKED else keep.coverSearch,
    )
    return copy(
        tracks = tracks.mapNotNull { if (it.id == drop.id) null else if (it.id == keep.id) merged else it },
        playlists = playlists.map { p -> if (drop.id !in p.trackIds) p else p.copy(trackIds = p.trackIds.map { if (it == drop.id) keep.id else it }.distinct()) },
        links = links.map { if (it.matchedTrackId == drop.id) it.copy(matchedTrackId = keep.id) else it },
        removed = listOf(RemovedSong(drop, keep.id, now, playlists.filter { drop.id in it.trackIds }.map { it.id })) +
            removed.map { if (it.keptId == drop.id) it.copy(keptId = keep.id) else it },
    )
}

/** Puts a removed song back, next to the kept one in the playlists it was in. It is never taken out again. */
fun LibraryData.withBack(id: String): LibraryData {
    val r = removed.firstOrNull { it.track.id == id } ?: return this
    return copy(
        tracks = if (tracks.any { it.id == id }) tracks else tracks + r.track,
        playlists = playlists.map { p ->
            if (p.id !in r.playlistIds || id in p.trackIds) p
            else p.copy(trackIds = p.trackIds.toMutableList().apply { add(if (r.keptId in this) indexOf(r.keptId) + 1 else size, id) })
        },
        removed = removed - r, apart = apart + id, forgotten = forgotten - id,
    )
}

/** Removed songs whose file may go: the copy that was kept is still in the library. */
val LibraryData.leaving get() = tracks.mapTo(HashSet()) { it.id }.let { ids -> removed.filter { it.file == FileFate.WAITING && it.keptId in ids } }

/**
 * Takes songs out of the library that are in it twice. Names only point at a pair: both files are then listened to
 * from start to end, and only when they hold the same recording does the lesser one go. Its file is moved to the
 * phone's trash, which Android asks the user about unless Lucy was given media access.
 */
@OptIn(FlowPreview::class)
class DuplicateFinder(
    private val context: Context, private val library: Library, settings: JsonStore<Settings>, importer: Importer,
    private val scope: CoroutineScope, private val message: (String) -> Unit,
) {
    /** Pairs that could not be checked now, for example because the memory card is out. */
    private val skipped = MutableStateFlow<Set<String>>(emptySet())
    val busy = MutableStateFlow(false)
    /** Android's own question, for the interface to show. */
    val question = MutableStateFlow<PendingIntent?>(null)
    private var asked: Asked? = null
    private class Asked(val ids: Set<String>, val restore: Boolean)

    init {
        val turns = combine(library.store.state, settings.state, importer.progress, skipped) { data, s, import, skipped ->
            if (!s.autoDuplicates || import?.running == true) null
            // Until the search has dealt with a song its names may still change. Without the search they are what they are.
            else findDuplicates(data.tracks, data.apart, data.different + skipped) { !it.wantsLook || !s.autoCovers }.firstOrNull()
        }.distinctUntilChanged { a, b -> a?.keep?.id == b?.keep?.id && a?.drop?.id == b?.drop?.id }.debounce(800)
        scope.launch(Dispatchers.Default) {
            while (true) {
                val pair = turns.first { busy.value = it != null; it != null }!!
                val key = pairKey(pair.keep.id, pair.drop.id)
                val same = try { soundsTheSame(pair) } catch (e: Exception) { Log.w("Lucy", "Could not compare two files", e); null }
                when (same) {
                    null -> skipped.update { it + key }
                    false -> library.store.update { it.copy(different = it.different + key) }
                    true -> library.store.update { it.without(pair, System.currentTimeMillis()) }
                }
            }
        }
    }

    private fun soundsTheSame(d: Duplicate): Boolean? {
        val keep = listen(d.keep) ?: return null
        val drop = listen(d.drop) ?: return null
        return keep.likeness(drop) >= LoudnessShape.SAME
    }

    /** Null when the file ends early, so a damaged copy is never the one that stays. */
    private fun listen(t: Track): LoudnessShape? {
        val shape = LoudnessShape()
        PcmReader.decode(context, Uri.parse(t.uri), t.codec) { data, frames, channels, rate -> shape.add(data, frames, channels, rate); true }
        return shape.takeIf { abs(it.seconds - t.duration) <= 2 }
    }

    // ---- Files ----

    /** Where the media store has a file. Files picked in Android's file browser have another address there. */
    private fun inStore(uri: String?): Uri? = runCatching {
        val u = Uri.parse(uri ?: return null)
        val item = when {
            u.authority == MediaStore.AUTHORITY -> u
            Build.VERSION.SDK_INT >= 29 && DocumentsContract.isDocumentUri(context, u) -> MediaStore.getMediaUri(context, u) ?: return null
            else -> return null
        }
        ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, ContentUris.parseId(item))
    }.getOrNull()

    private fun plays(t: Track) = runCatching {
        var heard = 0
        PcmReader.decode(context, Uri.parse(t.uri), t.codec) { _, frames, _, rate -> heard += frames; heard < rate / 2 }
        heard > 0
    }.getOrDefault(false)

    /** True when Android lets Lucy use the trash without asking each time. */
    val unasked get() = Build.VERSION.SDK_INT >= 31 && MediaStore.canManageMedia(context) && context.checkSelfPermission(READ) == PackageManager.PERMISSION_GRANTED

    /** Asks Android to move the files of removed duplicates to its trash. */
    fun trash() {
        if (question.value != null || asked != null) return
        scope.launch(Dispatchers.IO) {
            val songs = library.store.value.leaving.take(BATCH)
            val files = LinkedHashMap<String, Uri>()
            for (r in songs) {
                val keep = library.store.value.tracks.firstOrNull { it.id == r.keptId } ?: continue
                val file = inStore(r.track.uri)
                val kept = inStore(keep.uri)
                // Two library entries can lead to one file, for example after it was renamed. Then there is nothing to delete.
                if (Build.VERSION.SDK_INT >= 30 && file != null && kept != null && file != kept && plays(keep)) files[r.track.id] = file
            }
            library.store.update { d ->
                val tried = songs.mapTo(HashSet()) { it.track.id }
                d.copy(removed = d.removed.map { if (it.track.id !in tried) it else files[it.track.id]?.let { f -> it.copy(mediaUri = f.toString()) } ?: it.copy(file = FileFate.KEPT) })
            }
            if (files.isEmpty()) message("Those files can't be deleted from here. They're out of your library.")
            else ask(files.keys.toSet(), files.values.toList(), restore = false)
        }
    }

    private fun ask(ids: Set<String>, files: List<Uri>, restore: Boolean) {
        if (Build.VERSION.SDK_INT < 30) return
        try {
            val intent = MediaStore.createTrashRequest(context.contentResolver, files, !restore)
            asked = Asked(ids, restore)
            question.value = intent
        } catch (e: Exception) {
            Log.w("Lucy", "Android refused the request", e)
            message("Android wouldn't open its trash.")
        }
    }

    /** Android's question was answered. */
    fun answered(yes: Boolean) {
        val a = asked ?: return
        asked = null
        if (!yes) return
        if (a.restore) {
            scope.launch(Dispatchers.IO) { a.ids.forEach(::putBack) }
        } else {
            library.store.update { d -> d.copy(removed = d.removed.map { if (it.track.id in a.ids) it.copy(file = FileFate.TRASHED) else it }) }
            message(if (a.ids.size == 1) "Moved 1 duplicate to the trash" else "Moved ${a.ids.size} duplicates to the trash")
        }
    }

    /** Leaves the files where they are and stops offering. */
    fun keepFiles() = library.store.update { d -> d.copy(removed = d.removed.map { if (it.file == FileFate.WAITING) it.copy(file = FileFate.KEPT) else it }) }

    fun restore(song: RemovedSong) {
        if (question.value != null || asked != null) return
        scope.launch(Dispatchers.IO) {
            val file = song.mediaUri
            // Lucy may have been closed before she heard that Android had moved the file.
            if (file == null || song.file != FileFate.TRASHED && plays(song.track)) putBack(song.track.id)
            else ask(setOf(song.track.id), listOf(Uri.parse(file)), restore = true)
        }
    }

    private fun putBack(id: String) {
        val song = library.store.value.removed.firstOrNull { it.track.id == id } ?: return
        if (!plays(song.track)) return message("${song.track.title} is no longer on this phone")
        library.store.update { it.withBack(id) }
        message("${song.track.title} is back in your library")
    }

    companion object {
        val READ = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
        private const val BATCH = 200
    }
}
