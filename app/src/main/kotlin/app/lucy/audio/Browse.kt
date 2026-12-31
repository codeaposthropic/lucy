@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.lucy.audio

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import app.lucy.LucyApp
import app.lucy.core.LibraryFilter
import app.lucy.core.Track
import app.lucy.core.byLetter
import app.lucy.core.fill
import app.lucy.core.filterTracks
import app.lucy.core.groupAlbums
import app.lucy.core.groupArtists
import app.lucy.core.isFull
import java.io.File
import java.io.FileNotFoundException

/** Shows covers to Android Auto, which can't read Lucy's own folder. Nothing but the covers can be read, and nothing written. */
class CoverProvider : ContentProvider() {
    override fun onCreate() = true
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val name = uri.lastPathSegment.orEmpty()
        if (mode != "r" || !Regex("[A-Za-z0-9_-][A-Za-z0-9._-]*").matches(name)) throw FileNotFoundException()
        return ParcelFileDescriptor.open(File(File(context!!.filesDir, "covers"), name), ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun getType(uri: Uri) = "image/jpeg"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
}

/**
 * The library as a tree for the car: four tabs, then lists, then songs. A song in it is called "in:<list>|<track>",
 * so that playing one also queues the rest of its list.
 */
class BrowseTree(private val app: LucyApp) {
    private val library get() = app.library

    val root = folder(ROOT, "Lucy", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)

    private fun folder(id: String, title: String, type: Int, sub: String? = null, art: Track? = null) = MediaItem.Builder().setMediaId(id).setMediaMetadata(
        MediaMetadata.Builder().setTitle(title).setSubtitle(sub).setArtist(sub).setIsBrowsable(true).setIsPlayable(false).setMediaType(type).setArtworkUri(art?.let(::cover)).build(),
    ).build()

    private fun cover(t: Track): Uri? = when (val a = library.artwork(t)) {
        is File -> Uri.parse("content://${app.packageName}.covers/${a.name}")
        is String -> Uri.parse(a)
        else -> null
    }

    private fun song(list: String, t: Track): MediaItem = MediaItem.Builder().setMediaId("$IN$list|${t.id}")
        .setMediaMetadata(metadata(library, t, false).buildUpon().setArtworkUri(cover(t)).build()).build()

    /** Songs in the list called [id], or null when it holds lists. */
    fun songs(id: String): List<Track>? {
        val data = library.store.value
        val key = id.substringAfter(':')
        fun named(ids: List<String>) = ids.mapNotNull(library::find)
        return when {
            id == SONGS -> byLetter(data.tracks).tracks
            id == LIKED -> filterTracks(data.tracks, LibraryFilter.LIKED, "")
            id == RECENT -> data.tracks.sortedByDescending { it.addedAt }.take(100)
            id.startsWith("mix:") -> named(app.mixes.store.value.mixes.firstOrNull { it.id == key }?.trackIds.orEmpty())
            id.startsWith("list:") -> named(data.playlists.firstOrNull { it.id == key }?.trackIds.orEmpty())
            id.startsWith("smart:") -> data.smart.firstOrNull { it.id == key }?.fill(data.tracks, app.listening.value, System.currentTimeMillis()).orEmpty()
            id.startsWith("album:") -> groupAlbums(data.tracks).firstOrNull { it.key == key }?.tracks.orEmpty()
            id.startsWith("artist:") -> groupArtists(data.tracks).firstOrNull { it.key == key }?.tracks.orEmpty()
            id.startsWith("find:") -> search(key)
            else -> null
        }?.filter { it.isFull }
    }

    fun search(words: String) = filterTracks(library.store.value.tracks, LibraryFilter.ALL, words).filter { it.isFull }.take(100)
    fun results(words: String) = search(words).map { song("find:$words", it) }

    fun children(id: String): List<MediaItem>? {
        songs(id)?.let { l -> return l.map { song(id, it) } }
        val data = library.store.value
        return when (id) {
            ROOT -> listOf(
                folder(TODAY, "For you", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED), folder(LISTS, "Playlists", MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS),
                folder(ALBUMS, "Albums", MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS), folder(ARTISTS, "Artists", MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS),
            )
            TODAY -> app.mixes.today().map { folder("mix:${it.id}", it.name, MediaMetadata.MEDIA_TYPE_PLAYLIST, it.note, it.trackIds.firstNotNullOfOrNull(library::find)) } +
                folder(LIKED, "Favorites", MediaMetadata.MEDIA_TYPE_PLAYLIST) + folder(RECENT, "Recently added", MediaMetadata.MEDIA_TYPE_PLAYLIST) + folder(SONGS, "All songs", MediaMetadata.MEDIA_TYPE_PLAYLIST)
            LISTS -> data.playlists.map { p -> folder("list:${p.id}", p.name, MediaMetadata.MEDIA_TYPE_PLAYLIST, null, p.trackIds.firstNotNullOfOrNull(library::find)) } + data.smart.map { folder("smart:${it.id}", it.name, MediaMetadata.MEDIA_TYPE_PLAYLIST) }
            ALBUMS -> groupAlbums(data.tracks).map { folder("album:${it.key}", it.title, MediaMetadata.MEDIA_TYPE_ALBUM, it.artist, it.tracks[0]) }
            ARTISTS -> groupArtists(data.tracks).map { folder("artist:${it.key}", it.name, MediaMetadata.MEDIA_TYPE_ARTIST, null, it.tracks[0]) }
            else -> null
        }
    }

    fun item(id: String): MediaItem? = if (id == ROOT) root else if (id.startsWith(IN)) library.find(id.substringAfterLast('|'))?.let { song(id.removePrefix(IN).substringBeforeLast('|'), it) }
        else library.find(id)?.let { mediaItem(library, it, false) } ?: listOf(ROOT, TODAY, LISTS, ALBUMS, ARTISTS).firstNotNullOfOrNull { p -> children(p)?.firstOrNull { it.mediaId == id } }

    /** The songs to queue for what was tapped, and which comes first. Null for anything that isn't from this tree. */
    fun queue(id: String): Pair<List<Track>, Int>? {
        if (!id.startsWith(IN)) return null
        val track = id.substringAfterLast('|')
        val list = songs(id.removePrefix(IN).substringBeforeLast('|')) ?: return null
        val at = list.indexOfFirst { it.id == track }
        return if (at < 0) library.find(track)?.let { listOf(it) to 0 } else list to at
    }

    companion object {
        const val ROOT = "root"
        const val IN = "in:"
        private const val TODAY = "today"
        private const val LISTS = "lists"
        private const val ALBUMS = "albums"
        private const val ARTISTS = "artists"
        private const val SONGS = "songs"
        private const val LIKED = "liked"
        private const val RECENT = "recent"
    }
}
