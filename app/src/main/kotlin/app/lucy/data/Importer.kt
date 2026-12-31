package app.lucy.data

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.provider.OpenableColumns
import app.lucy.audio.FileSource
import app.lucy.audio.PcmReader
import app.lucy.core.NATURAL
import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.core.localTrackId
import app.lucy.core.parseLrc
import app.lucy.core.tags.Picture
import app.lucy.core.tags.TagReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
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
)

/** Reads music where it already is. Nothing is copied; only tags, covers and lyrics are kept by Lucy. */
class Importer(private val context: Context, private val library: Library, private val lyrics: LyricsRepo, private val scope: CoroutineScope) {
    private class Item(val uri: Uri, val name: String, val size: Long, val folder: String, val path: String)
    private class Found(val name: String?, val audio: List<Item>, val lyrics: Map<String, Item>, val covers: Map<String, Item>)

    val progress = MutableStateFlow<ImportProgress?>(null)
    private var job: Job? = null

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

    private fun run(asPlaylist: Boolean, find: () -> Found) {
        if (job?.isActive == true) return
        progress.value = ImportProgress(current = "Looking for music")
        job = scope.launch(Dispatchers.IO) {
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
                progress.value = p
            }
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

    private fun read(id: String, item: Item, found: Found): Track {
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

        val folderCover = found.covers[item.folder]
        val cover = tags.picture ?: folderCover?.let { c -> runCatching { FileSource(context, c.uri).use { Picture("image/*", it.read(0, minOf(it.size, 12_000_000).toInt())) } }.getOrNull() }
        val sidecar = found.lyrics[item.path.substringBeforeLast('.').lowercase()] ?: found.lyrics[item.name.substringBeforeLast('.').lowercase()]
        val words = sidecar?.let { s -> runCatching { FileSource(context, s.uri).use { it.read(0, minOf(it.size, 1_000_000).toInt()).decodeToString() } }.getOrNull() } ?: tags.lyrics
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
            fileName = item.name, fileSize = item.size, addedAt = System.currentTimeMillis(), replayGain = tags.replayGain, hasLyrics = hasLyrics,
        )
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
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE, Document.COLUMN_MIME_TYPE)
        while (pending.isNotEmpty()) {
            val (id, folder) = pending.removeFirst()
            context.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), columns, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: continue
                    if (name.startsWith(".")) continue
                    if (c.getString(3) == Document.MIME_TYPE_DIR) pending += c.getString(0) to "$folder/$name"
                    else out += Item(DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)), name, c.getLong(2), folder, "$folder/$name")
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
        val columns = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.SIZE, MediaStore.Audio.Media.DURATION)
        context.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, columns, "${MediaStore.Audio.Media.IS_MUSIC} != 0", null, null)?.use { c ->
            while (c.moveToNext()) {
                // Under 20 seconds is almost always a message tone or a game sound.
                if (c.getLong(3) in 1..19_999) continue
                val name = c.getString(1) ?: continue
                out += Item(Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, c.getLong(0).toString()), name, c.getLong(2), "", name)
            }
        }
        return sort(null, out)
    }

    private companion object {
        val AUDIO = setOf("flac", "alac", "wav", "wave", "aif", "aiff", "aifc", "mp3", "m4a", "m4b", "mp4", "ogg", "oga", "opus", "aac")
        val COVER_NAMES = listOf("cover", "folder", "front", "album", "albumart")
    }
}
