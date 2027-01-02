package app.lucy.data

import android.content.Context
import android.net.Uri
import app.lucy.core.FileFate
import app.lucy.core.Listening
import app.lucy.core.SpotifyTaste
import app.lucy.core.TrackKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@Serializable
data class BackupInfo(val format: Int = 0, val at: Long = 0)

/**
 * The library as it can be read on any phone. Addresses of files only mean something on the phone they were made on:
 * on another one the same address can belong to a different song, so they are left out and found again by name and size.
 */
fun LibraryData.portable() = copy(
    tracks = tracks.map { if (it.kind == TrackKind.LOCAL || it.uri != null) it.copy(uri = null) else it },
    removed = removed.map { it.copy(track = it.track.copy(uri = null), file = FileFate.KEPT, mediaUri = null) },
)

/** This library with everything from [backup] added. Nothing that is here now gets lost. */
fun LibraryData.joined(backup: LibraryData): LibraryData {
    val b = backup.portable()
    val here = tracks.associateBy { it.id }
    val there = b.tracks.associateBy { it.id }
    val joined = tracks.map { t ->
        val o = there[t.id] ?: return@map t
        // The address and folder are from this phone, and what was learned or chosen before comes from the backup.
        val names = if (t.namesByHand && !o.namesByHand) t else o
        val cover = if (o.coverFile != null || o.coverUrl != null) o else t
        o.copy(
            title = names.title, artist = names.artist, album = names.album, albumArtist = names.albumArtist, namesByHand = names.namesByHand, uri = t.uri, folder = t.folder ?: o.folder, liked = t.liked || o.liked,
            coverFile = cover.coverFile, coverUrl = cover.coverUrl, ownCover = cover.ownCover, coverSearch = cover.coverSearch,
            peaks = o.peaks ?: t.peaks, bpm = o.bpm ?: t.bpm, beat = if (o.bpm != null) o.beat else t.beat, hasLyrics = t.hasLyrics || o.hasLyrics, lyricSearch = maxOf(t.lyricSearch, o.lyricSearch),
            sound = o.sound ?: t.sound, theme = o.theme ?: t.theme, addedAt = minOf(t.addedAt, o.addedAt),
        )
    } + b.tracks.filter { it.id !in here }
    val ids = joined.mapTo(HashSet()) { it.id }
    val mine = playlists.associateBy { it.id }
    return LibraryData(
        tracks = joined,
        playlists = b.playlists.map { p -> mine[p.id]?.let { m -> p.copy(name = m.name, trackIds = (p.trackIds + m.trackIds).distinct()) } ?: p } + playlists.filter { p -> b.playlists.none { it.id == p.id } },
        links = links + b.links.filter { l -> links.none { it.videoId == l.videoId } },
        passing = (b.passing + passing).associateBy { it.id }.values.filter { it.id !in ids }.takeLast(400),
        demoLikes = demoLikes + b.demoLikes,
        removed = (removed + b.removed).distinctBy { it.track.id }.filter { it.track.id !in ids && it.keptId in ids },
        apart = apart + b.apart, different = different + b.different,
        forgotten = forgotten + b.forgotten - ids,
        smart = b.smart.filter { s -> smart.none { it.id == s.id } } + smart,
        pins = (b.pins + pins).distinct(),
    )
}

/** Settings from a backup. The YouTube key is a secret and never leaves the phone, so the one here stays. */
fun Settings.restored(backup: Settings) = backup.copy(youtubeKey = youtubeKey, nudges = nudges + backup.nudges, clipStarts = clipStarts + backup.clipStarts, exactClock = true, lastBackup = lastBackup)

/** Writes everything Lucy knows to one ZIP file, and brings it back. The music itself is not in it. */
class Backup(
    private val context: Context, private val library: Library, private val settings: JsonStore<Settings>,
    private val listening: JsonStore<Listening>, private val spotify: JsonStore<SpotifyTaste>, private val importer: Importer,
) {
    /** @property missing songs whose file is not on this phone */
    class Restored(val songs: Int, val playlists: Int, val missing: Int)

    suspend fun save(target: Uri) = withContext(Dispatchers.IO) {
        try {
            (context.contentResolver.openOutputStream(target, "wt") ?: throw IOException("No file")).buffered().use(::write)
        } catch (e: SecurityException) { throw IOException(e) }
        settings.update { it.copy(lastBackup = System.currentTimeMillis()) }
    }

    fun write(out: OutputStream) = ZipOutputStream(out).use { zip ->
        fun <T> put(name: String, serializer: KSerializer<T>, value: T) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(AppJson.encodeToString(serializer, value).toByteArray())
            zip.closeEntry()
        }
        val data = library.store.value.portable()
        put(INFO, BackupInfo.serializer(), BackupInfo(FORMAT, System.currentTimeMillis()))
        put(LIBRARY, LibraryData.serializer(), data)
        put(SETTINGS, Settings.serializer(), settings.value.copy(youtubeKey = ""))
        put(LISTENING, Listening.serializer(), listening.value)
        put(SPOTIFY, SpotifyTaste.serializer(), spotify.value)
        // Pictures are packed already.
        zip.setLevel(1)
        val used = (data.tracks + data.removed.map { it.track }).flatMapTo(HashSet()) { listOfNotNull(it.coverFile, it.ownCover) }
        val files = library.lyrics.listFiles().orEmpty().map { "lyrics/" to it } + used.map { "covers/" to File(library.covers, it) }
        for ((folder, file) in files) if (file.isFile) {
            zip.putNextEntry(ZipEntry(folder + file.name))
            file.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
        // Without this last entry a file that was only copied halfway would look whole.
        zip.putNextEntry(ZipEntry(END))
        zip.closeEntry()
    }

    suspend fun restore(source: Uri): Restored = withContext(Dispatchers.IO) {
        try {
            (context.contentResolver.openInputStream(source) ?: throw IOException("No file")).buffered().use(::read)
        } catch (e: SecurityException) { throw IOException(e) } catch (e: IllegalArgumentException) { throw IOException(e) }
    }

    /** Nothing is changed before the whole file was read and understood. */
    fun read(input: InputStream): Restored {
        val temp = File(context.cacheDir, "restore").apply { deleteRecursively(); mkdirs() }
        try {
            val texts = HashMap<String, String>()
            var total = 0L
            var whole = false
            ZipInputStream(input).use { zip ->
                for (e in generateSequence { zip.nextEntry }) {
                    val name = e.name
                    if (name == END) whole = true
                    val folder = name.substringBefore('/', "")
                    val plain = name.substringAfter('/')
                    val limit = if (folder.isEmpty()) 100_000_000L else 20_000_000L
                    if (e.isDirectory || folder.isNotEmpty() && (folder !in FOLDERS || !SAFE.matches(plain)) || folder.isEmpty() && name !in TEXTS) continue
                    val file = File(temp, "$folder-$plain")
                    file.outputStream().use { out ->
                        val buffer = ByteArray(65_536)
                        var size = 0L
                        while (true) {
                            val n = zip.read(buffer)
                            if (n < 0) break
                            size += n; total += n
                            if (size > limit || total > 4_000_000_000L) throw IOException("Too large for a backup")
                            out.write(buffer, 0, n)
                        }
                    }
                    if (folder.isEmpty()) texts[name] = file.readText()
                }
            }
            fun <T> get(name: String, serializer: KSerializer<T>): T? = texts[name]?.let { AppJson.decodeFromString(serializer, it) }
            val info = get(INFO, BackupInfo.serializer()) ?: throw IOException("Not a backup of Lucy")
            if (info.format > FORMAT) throw NewerBackup()
            if (!whole) throw IOException("The end is missing")
            val data = get(LIBRARY, LibraryData.serializer()) ?: throw IOException("Not a backup of Lucy")
            val set = get(SETTINGS, Settings.serializer())
            val heard = get(LISTENING, Listening.serializer())
            val taste = get(SPOTIFY, SpotifyTaste.serializer())

            for (f in temp.listFiles().orEmpty()) {
                val folder = f.name.substringBefore('-')
                val target = File(when (folder) { "lyrics" -> library.lyrics; "covers" -> library.covers; else -> continue }, f.name.substringAfter('-'))
                if (!target.exists() && !f.renameTo(target)) f.copyTo(target)
            }
            library.store.update { it.joined(data) }
            if (set != null) settings.update { it.restored(set) }
            if (heard != null) listening.update { it.joined(heard) }
            if (taste != null && !taste.isEmpty && spotify.value.isEmpty) spotify.update { taste }
            importer.relink()
            library.store.write()
            return Restored(data.tracks.size, data.playlists.size + data.smart.size, missing())
        } finally {
            temp.deleteRecursively()
        }
    }

    fun missing() = library.store.value.tracks.count { it.kind == TrackKind.LOCAL && it.uri == null }

    /** Made by a later version of Lucy. */
    class NewerBackup : IOException()

    private companion object {
        const val FORMAT = 1
        const val END = "end"
        const val INFO = "lucy.json"
        const val LIBRARY = "library.json"
        const val SETTINGS = "settings.json"
        const val LISTENING = "listening.json"
        const val SPOTIFY = "spotify.json"
        val TEXTS = setOf(INFO, LIBRARY, SETTINGS, LISTENING, SPOTIFY)
        val FOLDERS = setOf("lyrics", "covers")
        val SAFE = Regex("[A-Za-z0-9_-][A-Za-z0-9._-]{0,120}")
    }
}
