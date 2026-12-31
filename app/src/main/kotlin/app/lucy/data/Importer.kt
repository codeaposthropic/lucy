package app.lucy.data

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.provider.OpenableColumns
import app.lucy.audio.FileSource
import app.lucy.audio.PcmReader
import app.lucy.core.NATURAL
import app.lucy.core.PhoneFile
import app.lucy.core.SHORTEST_SONG
import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.core.Watch
import app.lucy.core.isMissing
import app.lucy.core.localTrackId
import app.lucy.core.newFiles
import app.lucy.core.parseLrc
import app.lucy.core.tags.Picture
import app.lucy.core.tags.TagReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.security.MessageDigest

data class ImportProgress(
    val current: String = "",
    val done: Int = 0,
    val total: Int = 0,
    val added: Int = 0,
    val duplicates: Int = 0,
    /** Name and reason for everything that was refused. */
    val rejected: List<Pair<String, String>> = emptyList(),
    val running: Boolean = true,
    val playlist: String? = null,
    /** Lucy found the songs herself. */
    val automatic: Boolean = false,
)

/** Reads music where it already is. Nothing is copied; only tags, covers and lyrics are kept by Lucy. */
class Importer(private val context: Context, private val library: Library, private val lyrics: LyricsRepo, private val scope: CoroutineScope) {
    private class Item(val uri: Uri, val name: String, val size: Long, val folder: String, val path: String, val modified: Long = 0, val added: Long? = null, val location: String = path)
    private class Found(val name: String?, val audio: List<Item>, val lyrics: Map<String, Item>, val covers: Map<String, Item>)

    val progress = MutableStateFlow<ImportProgress?>(null)
    private var job: Job? = null
    private var automatic = false

    fun folder(tree: Uri, asPlaylist: Boolean) {
        context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        run(asPlaylist) { walk(tree) }
    }

    fun files(uris: List<Uri>) {
        for (u in uris) runCatching { context.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        run(false) { sort(null, uris.mapNotNull(::describe)) }
    }

    /** Everything Android already lists as music. Needs the audio permission. */
    fun phone() = run(false) { mediaStore() }

    fun cancel() { job?.cancel(); progress.value = progress.value?.copy(running = false) }
    fun dismiss() { if (progress.value?.running != true) progress.value = null }

    val mayReadPhone get() = context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** Folders on this phone that were imported and can still be read. Cloud folders are left alone: listing them costs data. */
    private val folders get() = context.contentResolver.persistedUriPermissions.filter { it.isReadPermission && it.uri.authority == "com.android.externalstorage.documents" && DocumentsContract.isTreeUri(it.uri) }.map { it.uri }

    /**
     * Adds the songs that reached the phone since the last look, and nothing else. Quiet when there are none.
     * Returns what to remember for the next look and whether a file was still being copied.
     */
    suspend fun addNew(watch: Watch): Pair<Watch, Boolean> {
        var result = watch to false
        val mine = synchronized(this) {
            val before = job
            scope.launch(Dispatchers.IO) {
                before?.join()
                val phone = if (mayReadPhone) runCatching(::mediaStore).getOrNull() else null
                val trees = folders.mapNotNull { tree -> runCatching { tree.toString() to walk(tree) }.getOrNull() }
                val sources = (listOfNotNull(phone?.let { null to it }) + trees).flatMap { (tree, found) ->
                    found.audio.map { PhoneFile(localTrackId(it.name, it.size), it.uri.toString(), it.location, it.modified, it.added, tree) to (it to found) }
                }
                tidy(sources.map { it.second.first })
                val data = library.store.value
                val new = newFiles(sources.map { it.first }, data.tracks, data.forgotten + data.removed.map { it.track.id }, watch, System.currentTimeMillis())
                result = new.watch to new.unfinished
                if (new.add.isEmpty()) return@launch
                val byUri = sources.associate { (file, item) -> file.uri to item }
                val refused = HashSet<String>()
                var p = ImportProgress(total = new.add.size, automatic = true)
                for (file in new.add) {
                    if (!isActive) break
                    val (item, found) = byUri.getValue(file.uri)
                    p = p.copy(current = item.name)
                    progress.value = p
                    try {
                        library.save(read(file.id, item, found, SHORTEST_SONG))
                        p = p.copy(added = p.added + 1)
                    } catch (_: Exception) {
                        // Not worth a message, because nobody asked for this file. One that has gone missing gets another chance.
                        if (readable(file.uri)) refused += file.id
                    }
                    p = p.copy(done = p.done + 1)
                    progress.value = p
                }
                progress.value = if (p.added > 0) p.copy(running = false, current = "") else null
                result = new.watch.copy(seen = new.watch.seen + refused) to new.unfinished
            }.also { job = it; automatic = true }
        }
        try {
            mine.join()
        } catch (e: CancellationException) {
            mine.cancel()
            progress.update { if (it?.automatic == true && it.running) it.copy(running = false) else it }
            throw e
        }
        return result
    }

    @Synchronized private fun run(asPlaylist: Boolean, find: () -> Found) {
        // What someone asks for goes before what Lucy does by herself.
        val before = job?.takeIf { it.isActive }
        if (before != null && !automatic) return
        before?.cancel()
        automatic = false
        progress.value = ImportProgress(current = "Looking for music")
        job = scope.launch(Dispatchers.IO) {
            before?.join()
            progress.value = ImportProgress(current = "Looking for music")
            val found = runCatching(find).getOrElse {
                progress.value = ImportProgress(running = false, rejected = listOf("Folder" to "Android would not open it"))
                return@launch
            }
            var p = ImportProgress(total = found.audio.size)
            val ids = ArrayList<String>()
            for (item in found.audio) {
                if (!isActive) return@launch
                p = p.copy(current = item.name)
                progress.value = p
                val id = localTrackId(item.name, item.size)
                val known = library.find(id)
                if (known != null && known.id != id) {
                    // A duplicate Lucy took out before. The copy she kept stands in for it.
                    ids += known.id
                    p = p.copy(duplicates = p.duplicates + 1)
                } else if (known != null) {
                    // Lyrics put next to a file that was imported before.
                    sidecar(item, found)?.let(::words)?.takeIf { parseLrc(it, "")?.synced == true && lyrics.import(id, it) }?.let { library.change(id) { t -> t.copy(hasLyrics = true) } }
                    // Same file from a new place, for example after it was moved: point to it again.
                    if (known.uri != item.uri.toString() && !readable(known.uri)) library.change(id) { it.copy(uri = item.uri.toString()) }
                    ids += id
                    p = p.copy(duplicates = p.duplicates + 1)
                } else {
                    try {
                        val track = read(id, item, found)
                        library.save(track)
                        ids += id
                        p = p.copy(added = p.added + 1)
                    } catch (e: Exception) {
                        p = p.copy(rejected = p.rejected + (item.name to (e as? Refused)?.message.orEmpty().ifEmpty { "Could not be decoded" }))
                    }
                }
                p = p.copy(done = p.done + 1)
                // Stopped while this file was being read. Saying "running" again would leave the card there forever.
                if (!isActive) return@launch
                progress.value = p
            }
            tidy(found.audio)
            val name = found.name
            if (asPlaylist && name != null && ids.isNotEmpty()) {
                val existing = library.store.value.playlists.firstOrNull { it.name == name }
                if (existing == null) library.createPlaylist(name, ids.distinct())
                else library.addTo(existing.id, ids.distinct().mapNotNull(library::find))
                p = p.copy(playlist = name)
            }
            progress.value = p.copy(running = false, current = "")
        }
    }

    private class Refused(message: String) : Exception(message)

    private fun readable(uri: String?) = uri != null && runCatching { context.contentResolver.openFileDescriptor(Uri.parse(uri), "r")!!.close() }.isSuccess

    private fun read(id: String, item: Item, found: Found, shortest: Double = 0.0): Track {
        if (item.size == 0L) throw Refused("Empty file")
        val tags = FileSource(context, item.uri).use { src ->
            if (src.size == 0L) throw Refused("Empty file")
            TagReader.read(src) ?: throw Refused("Not a music file Lucy can play")
        }
        // Decode the first half second. This is what catches truncated and mislabelled files.
        var heard = 0
        var rate = tags.sampleRate ?: 0
        try {
            PcmReader.decode(context, item.uri, tags.codec) { _, frames, _, r -> heard += frames; rate = r; heard < r / 2 }
        } catch (e: Exception) {
            throw Refused("Damaged, or in a format this phone can't decode")
        }
        if (heard == 0) throw Refused("No sound in this file")
        val duration = tags.duration?.takeIf { it > 0 } ?: retrieverDuration(item.uri)
        if (duration <= 0) throw Refused("No playable length")
        if (duration < shortest) throw Refused("Too short for a song")

        val folderCover = found.covers[item.folder]
        val cover = tags.picture ?: folderCover?.let { c -> runCatching { FileSource(context, c.uri).use { Picture("image/*", it.read(0, minOf(it.size, 12_000_000).toInt())) } }.getOrNull() }
        val words = sidecar(item, found)?.let(::words) ?: tags.lyrics
        val hasLyrics = words != null && parseLrc(words, "")?.synced == true && lyrics.import(id, words)

        val stem = item.name.substringBeforeLast('.')
        val guess = Regex("""^(?:(\d{1,3})[\s._-]+)?(?:(.+?)\s+-\s+)?(.+)$""").find(stem)
        val folders = item.folder.split('/').filter { it.isNotEmpty() }
        return Track(
            id = id, kind = TrackKind.LOCAL,
            title = tags.title ?: guess?.groupValues?.get(3) ?: stem,
            artist = tags.artist ?: guess?.groupValues?.get(2)?.ifEmpty { null } ?: "Unknown artist",
            album = tags.album ?: folders.lastOrNull() ?: "", albumArtist = tags.albumArtist,
            trackNo = tags.trackNo ?: guess?.groupValues?.get(1)?.toIntOrNull(), discNo = tags.discNo, year = tags.year, genre = tags.genre,
            duration = duration, codec = tags.codec, lossless = tags.lossless, sampleRate = rate, bitDepth = tags.bitDepth,
            bitrate = (item.size * 8 / duration).toInt(), uri = item.uri.toString(), coverFile = cover?.let(::storeCover),
            fileName = item.name, fileSize = item.size, addedAt = System.currentTimeMillis(), replayGain = tags.replayGain, hasLyrics = hasLyrics, folder = folderOf(item),
        )
    }

    private fun sidecar(item: Item, found: Found) = found.lyrics[item.path.substringBeforeLast('.').lowercase()] ?: found.lyrics[item.name.substringBeforeLast('.').lowercase()]
    private fun words(file: Item) = runCatching { FileSource(context, file.uri).use { it.read(0, minOf(it.size, 1_000_000).toInt()).decodeToString() } }.getOrNull()

    /** "/storage/emulated/0/Music/Old/x.mp3" lies in "Music/Old". */
    private fun folderOf(item: Item) = item.location.replace(Regex("^/storage/(emulated/\\d+|[^/]+)/"), "").substringBeforeLast('/', "").trim('/')

    /** Finds the files of songs that came back from a backup, and learns folders that were not kept before 1.13. */
    private fun tidy(files: List<Item>) = library.store.update { d ->
        if (d.tracks.none { it.isMissing || it.kind == TrackKind.LOCAL && it.folder == null } && d.removed.none { it.track.isMissing }) d
        else files.associateBy { localTrackId(it.name, it.size) }.let { by -> d.relinked(by.mapValues { it.value.uri.toString() }, by.mapValues { folderOf(it.value) }) }
    }

    /** Looks for the files of restored songs in everything Lucy may read. Call off the main thread. */
    fun relink() {
        if (mayReadPhone) runCatching(::mediaStore).getOrNull()?.let { tidy(it.audio) }
        for (tree in folders) runCatching { walk(tree) }.getOrNull()?.let { tidy(it.audio) }
    }

    private fun retrieverDuration(uri: Uri): Double {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(context, uri)
            (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0) / 1000.0
        } catch (_: Exception) { 0.0 } finally { r.release() }
    }

    /** One file per picture, however many songs share it. Pictures that do not decode are dropped here. */
    private fun storeCover(p: Picture): String? {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(p.data, 0, p.data.size, size)
        if (size.outWidth <= 0) return null
        val name = MessageDigest.getInstance("SHA-1").digest(p.data).take(10).joinToString("") { "%02x".format(it) } + ".img"
        val file = File(library.covers, name)
        if (!file.exists()) file.writeBytes(p.data)
        return name
    }

    private fun walk(tree: Uri): Found {
        val out = ArrayList<Item>()
        val root = DocumentsContract.getTreeDocumentId(tree)
        val pending = ArrayDeque(listOf(root to ""))
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE, Document.COLUMN_MIME_TYPE, Document.COLUMN_LAST_MODIFIED)
        while (pending.isNotEmpty()) {
            val (id, folder) = pending.removeFirst()
            context.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), columns, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: continue
                    if (name.startsWith(".")) continue
                    if (c.getString(3) == Document.MIME_TYPE_DIR) pending += c.getString(0) to "$folder/$name"
                    else out += Item(DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)), name, c.getLong(2), folder, "$folder/$name", c.getLong(4), location = "${root.substringAfter(':')}$folder/$name")
                }
            }
        }
        val rootName = context.contentResolver.query(DocumentsContract.buildDocumentUriUsingTree(tree, root), arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: root.substringAfterLast('/').substringAfterLast(':')
        return sort(rootName, out)
    }

    private fun sort(name: String?, items: List<Item>): Found {
        fun ext(i: Item) = i.name.substringAfterLast('.', "").lowercase()
        val byPath = HashMap<String, Item>()
        for (i in items.filter { ext(it) == "lrc" }) { byPath[i.path.substringBeforeLast('.').lowercase()] = i; byPath.putIfAbsent(i.name.substringBeforeLast('.').lowercase(), i) }
        val pictures = items.filter { ext(it) in setOf("jpg", "jpeg", "png", "webp") }.groupBy { it.folder }
            .mapValues { (_, l) -> l.minBy { p -> COVER_NAMES.indexOf(p.name.substringBeforeLast('.').lowercase()).let { if (it < 0) 99 else it } } }
        return Found(name, items.filter { ext(it) in AUDIO }.sortedWith(compareBy(NATURAL) { it.path }), byPath, pictures)
    }

    private fun describe(uri: Uri): Item? = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
        if (c.moveToFirst()) Item(uri, c.getString(0) ?: return null, c.getLong(1), "", c.getString(0)) else null
    }

    private fun mediaStore(): Found {
        val out = ArrayList<Item>()
        val columns = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.SIZE, MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATE_MODIFIED, MediaStore.Audio.Media.DATE_ADDED, MediaStore.Audio.Media.DATA)
        context.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, columns, "${MediaStore.Audio.Media.IS_MUSIC} != 0", null, null)?.use { c ->
            while (c.moveToNext()) {
                if (c.getLong(3) in 1 until (SHORTEST_SONG * 1000).toLong()) continue
                val name = c.getString(1) ?: continue
                out += Item(Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, c.getLong(0).toString()), name, c.getLong(2), "", name, c.getLong(4) * 1000, c.getLong(5) * 1000, c.getString(6) ?: name)
            }
        }
        return sort(null, out)
    }

    companion object {
        /** What Android asks for before it lists the music on the phone. */
        val PERMISSION = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
        private val AUDIO = setOf("flac", "alac", "wav", "wave", "aif", "aiff", "aifc", "mp3", "m4a", "m4b", "mp4", "ogg", "oga", "opus", "aac")
        private val COVER_NAMES = listOf("cover", "folder", "front", "album", "albumart")
    }
}
