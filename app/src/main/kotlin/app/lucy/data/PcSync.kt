package app.lucy.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.MediaStore
import android.provider.Settings.Global
import android.util.Log
import app.lucy.core.Playlist
import app.lucy.core.Track
import app.lucy.core.localTrackId
import app.lucy.core.pc.CantPair
import app.lucy.core.pc.CantStore
import app.lucy.core.pc.NotPaired
import app.lucy.core.pc.PairLink
import app.lucy.core.pc.PairProblem
import app.lucy.core.pc.Pc
import app.lucy.core.pc.PcClient
import app.lucy.core.pc.PcCommand
import app.lucy.core.pc.PcDone
import app.lucy.core.pc.PcFinder
import app.lucy.core.pc.PcPairing
import app.lucy.core.pc.PcRefused
import app.lucy.core.pc.PcSong
import app.lucy.core.pc.PhoneLibrary
import app.lucy.core.pc.PhonePlaylist
import app.lucy.core.pc.PhoneSide
import app.lucy.core.pc.Route
import app.lucy.core.pc.forPc
import app.lucy.core.pc.visit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.DatagramSocket
import java.net.Proxy
import java.net.URL
import java.util.UUID

@Serializable
data class PcState(
    val phoneId: String = UUID.randomUUID().toString(),
    val pc: Pc? = null,
    /** Hold the line to the PC all the time, with a notification, so songs come within seconds. */
    val always: Boolean = false,
    /** When the PC was last reached. */
    val seen: Long = 0,
    /** The PC no longer knows this phone. */
    val dropped: Boolean = false,
)

enum class PcPhase { AWAY, LOOKING, CONNECTED, RECEIVING }
data class PcStatus(val phase: PcPhase = PcPhase.AWAY, val song: String = "", val left: Int = 0, val part: Float = 0f)

/** What a command from the PC does to the library. */
fun LibraryData.after(c: PcCommand): LibraryData {
    fun song(edit: (Track) -> Track) = copy(tracks = tracks.map { if (it.id == c.song) edit(it) else it })
    return when (c.`do`) {
        "name" -> song {
            // New names are also a new chance to find a cover and lyrics.
            it.copy(title = c.title, artist = c.artist.ifEmpty { "Unknown artist" }, album = c.album, namesByHand = true, coverSearch = if (it.lacksCover) 0 else it.coverSearch, lyricSearch = if (it.hasLyrics) it.lyricSearch else 0)
        }
        "like" -> song { it.copy(liked = c.on) }
        "playlist" -> {
            val ids = tracks.mapTo(HashSet()) { it.id }
            val kept = removed.associate { it.track.id to it.keptId }
            val songs = c.songs.map { if (it in ids) it else kept[it] ?: it }.filter { it in ids }.distinct()
            if (playlists.any { it.id == c.playlist }) copy(playlists = playlists.map { if (it.id == c.playlist) it.copy(name = c.name, trackIds = songs) else it })
            else copy(playlists = playlists + Playlist(c.playlist, c.name, songs, System.currentTimeMillis()))
        }
        "dropPlaylist" -> copy(playlists = playlists.filter { it.id != c.playlist })
        else -> this
    }
}

fun LibraryData.forPc() = PhoneLibrary(
    tracks.map { it.forPc() }, playlists.map { PhonePlaylist(it.id, it.name, it.trackIds) }, forgotten.sorted(),
    removed.associate { it.track.id to it.keptId }.toSortedMap(),
)

/**
 * Brings music over from Lucy on the PC. The phone always calls the PC: right away while Lucy is open, and now and then
 * by a job while she is closed. Android decides when such a job runs.
 */
class PcSync(private val context: Context, private val library: Library, private val importer: Importer, private val scope: CoroutineScope, private val message: (String) -> Unit) : PhoneSide {
    val store = JsonStore(File(context.filesDir, "pc.json"), PcState.serializer(), PcState(), scope).also { it.write() }
    val status = MutableStateFlow(PcStatus())
    private val holders = MutableStateFlow(0)
    private val turn = Mutex()
    private val nudge = Channel<Unit>(Channel.CONFLATED)
    private val net = context.getSystemService(ConnectivityManager::class.java)
    @Volatile private var wifi: Network? = null

    private val route = object : Route {
        override fun open(url: URL) = wifi?.openConnection(url, Proxy.NO_PROXY) ?: super.open(url)
        override fun socket() = super.socket().also { s -> wifi?.let { n -> runCatching { n.bindSocket(s) } } }
        override fun datagram(): DatagramSocket = super.datagram().also { s -> wifi?.let { n -> runCatching { n.bindSocket(s) } } }
    }

    init {
        // Android may prefer mobile data when the Wi-Fi has no internet. The PC is on the Wi-Fi either way.
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
        runCatching {
            net.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { wifi = network; nudge.trySend(Unit) }
                override fun onLost(network: Network) { if (wifi == network) wifi = null }
            })
        }
        scope.launch(Dispatchers.IO) {
            combine(holders.map { it > 0 }, store.state.map { s -> s.pc?.let { it.id to it.token } }) { held, pc -> held && pc != null }.distinctUntilChanged().collectLatest { if (it) stay() }
        }
        scope.launch { store.state.map { it.pc != null }.distinctUntilChanged().collect { PcJob.schedule(context, it) } }
    }

    /** While someone holds on, the phone hears of news at once. */
    fun hold() = holders.update { it + 1 }
    fun release() {
        holders.update { maxOf(0, it - 1) }
        // What was under way goes on in a job, because Android soon freezes an app nobody looks at.
        if (holders.value == 0 && store.value.pc != null && status.value.phase == PcPhase.RECEIVING) PcJob.now(context)
    }
    fun look() { nudge.trySend(Unit) }

    private suspend fun stay() {
        var misses = 0
        try {
            while (store.value.pc != null) {
                nudge.tryReceive()
                val rev = go()
                if (rev != null) {
                    misses = 0
                    val pc = store.value.pc ?: return
                    status.value = PcStatus(PcPhase.CONNECTED)
                    val now = try { calling(pc) { it.waitForWork(rev) } } catch (_: IOException) { null }
                    if (now != null) store.update { it.copy(seen = System.currentTimeMillis()) }
                } else {
                    // A PC that stays off is asked less and less often. Coming back to the Wi-Fi starts afresh.
                    val pause = PAUSES[minOf(misses++, PAUSES.lastIndex)]
                    if (withTimeoutOrNull(pause) { nudge.receive() } != null) misses = 0
                }
            }
        } finally {
            status.value = PcStatus()
        }
    }

    /** Runs a call that blocks, and cuts it off when the coroutine is cancelled. */
    private suspend fun <T> calling(pc: Pc, block: (PcClient) -> T): T = coroutineScope {
        val client = PcClient(pc, route)
        val guard = launch(Dispatchers.Default) { try { awaitCancellation() } finally { client.close() } }
        try { withContext(Dispatchers.IO) { block(client) } } finally { guard.cancel() }
    }

    /** One visit to the PC. Null when it could not be finished; what came in until then stays. */
    suspend fun go(): Long? = turn.withLock {
        val known = store.value.pc ?: return null
        status.value = PcStatus(PcPhase.LOOKING)
        val awake = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lucy:pc")
        awake.acquire(LONGEST_MS)
        val before = library.store.value.tracks.size
        try {
            val pc = withContext(Dispatchers.IO) { PcFinder.reach(known, route) } ?: return null
            if (pc != known) store.update { if (it.pc?.id == pc.id && it.pc.token == pc.token) it.copy(pc = pc) else it }
            val result = calling(pc) { visit(it, this) }
            store.update { it.copy(seen = System.currentTimeMillis()) }
            library.store.write()
            result.rev
        } catch (_: NotPaired) {
            store.update { if (it.pc?.token == known.token) it.copy(pc = null, always = false, dropped = true) else it }
            PcService.follow(context, false)
            null
        } catch (e: IOException) {
            Log.i("Lucy", "The visit to the PC broke off", e)
            null
        } finally {
            if (awake.isHeld) awake.release()
            val added = library.store.value.tracks.size - before
            if (added > 0) message(if (added == 1) "1 song came from ${known.name}" else "$added songs came from ${known.name}")
            status.value = PcStatus()
        }
    }

    // ---- Pairing ----

    suspend fun pair(link: PairLink) = withContext(Dispatchers.IO) {
        val name = runCatching { Global.getString(context.contentResolver, Global.DEVICE_NAME) }.getOrNull()?.ifBlank { null } ?: "${Build.MANUFACTURER} ${Build.MODEL}"
        val pc = PcPairing.pair(link, store.value.phoneId, name, route)
        store.update { it.copy(pc = pc, seen = System.currentTimeMillis(), dropped = false) }
        store.write()
    }

    fun unpair() {
        val pc = store.value.pc ?: return
        store.update { it.copy(pc = null, always = false, dropped = false) }
        PcService.follow(context, false)
        scope.launch(Dispatchers.IO) { runCatching { calling(pc) { it.bye() } } }
    }

    fun always(on: Boolean) {
        store.update { it.copy(always = on) }
        PcService.follow(context, on)
    }

    // ---- What the PC asks for ----

    override fun library() = library.store.value.forPc()

    override fun carryOut(command: PcCommand): PcDone {
        if (command.`do` == "remove") {
            val track = library.store.value.tracks.firstOrNull { it.id == command.song } ?: return PcDone(command.id)
            library.remove(track)
            // Only the copy Lucy made herself. Any other file on the phone belongs to the user.
            if (track.fromPc) runCatching {
                val uri = Uri.parse(track.uri)
                if (uri.scheme == "file") File(uri.path!!).delete()
                else context.contentResolver.delete(Uri.withAppendedPath(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), uri.lastPathSegment), null, null)
            }.onFailure { Log.w("Lucy", "Could not delete a copy", it) }
        } else library.store.update { it.after(command) }
        return PcDone(command.id)
    }

    override fun receive(song: PcSong, from: PcClient, left: Int): PcDone {
        if (library.isSaved(song.id)) return PcDone(song.id)
        if (song.id != localTrackId(song.name, song.size)) return PcDone(song.id, false, "The PC and the phone don't agree on this file")
        // The Music folder is on the same storage as this one.
        if (context.filesDir.usableSpace < song.size + ROOM) return PcDone(song.id, false, "The phone is full")
        val name = song.name.substringBeforeLast('.')
        val target = Target.create(context, song.name)
        var kept = false
        val extras = ArrayList<File>()
        fun extra(end: String, bytes: ByteArray) = File.createTempFile("pc", end, context.cacheDir).also { extras += it; it.writeBytes(bytes) }
        try {
            var shown = 0L
            target.open(context).buffered(262_144).use { out ->
                from.song(song, out) { part ->
                    val now = System.nanoTime()
                    if (now - shown > 200_000_000) { shown = now; status.value = PcStatus(PcPhase.RECEIVING, name, left, part) }
                }
            }
            // Songs come without their words and picture rather than not at all.
            val words = if (song.lyrics) fetched { extra(".lrc", from.lyrics(song.id).toByteArray()) } else null
            val picture = if (song.art) fetched { extra(".jpg", from.art(song.id)) } else null
            val track = importer.fromPc(song.id, target.made, song.name, song.size, song.folder, words, picture)
            library.save(track.copy(uri = target.uri.toString(), fromPc = true))
            // Written down before the file shows up, so that the look for new songs doesn't add it a second time.
            library.store.write()
            kept = true
            target.finish(context)
            return PcDone(song.id)
        } catch (e: Importer.Refused) {
            return PcDone(song.id, false, e.message.orEmpty())
        } catch (e: CantStore) {
            Log.w("Lucy", "Could not store a song", e)
            return PcDone(song.id, false, "The phone couldn't store it")
        } catch (e: PcRefused) {
            return PcDone(song.id, false, "The file changed on the PC. Send it again")
        } finally {
            if (!kept) target.delete(context)
            extras.forEach { it.delete() }
        }
    }

    private fun fetched(get: () -> File): File? = try { get() } catch (_: PcRefused) { null }

    override fun cover(name: String): ByteArray = runCatching {
        val file = File(library.covers, name)
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, size)
        var step = 1
        while (minOf(size.outWidth, size.outHeight) / (step * 2) >= 300) step *= 2
        val picture = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = step })
        java.io.ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }.getOrDefault(ByteArray(0))

    /** Where a song is written: the phone's Music folder, or on old Androids Lucy's own part of it. */
    private class Target(/** As Lucy keeps it. */ val uri: Uri, /** As Android made it, for as long as it is unfinished. */ val made: Uri, private val file: File?) {
        fun open(context: Context): OutputStream = file?.outputStream() ?: context.contentResolver.openOutputStream(made, "w") ?: throw CantStore(IOException("No file"))
        fun finish(context: Context) { if (file == null) context.contentResolver.update(made, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null) }
        fun delete(context: Context) { if (file != null) file.delete() else runCatching { context.contentResolver.delete(made, null, null) } }

        companion object {
            fun create(context: Context, name: String): Target {
                if (Build.VERSION.SDK_INT >= 29) runCatching {
                    val values = ContentValues().apply {
                        put(MediaStore.Audio.Media.DISPLAY_NAME, name)
                        put(MediaStore.Audio.Media.MIME_TYPE, MIME[name.substringAfterLast('.').lowercase()] ?: "audio/mpeg")
                        put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/Lucy")
                        put(MediaStore.Audio.Media.IS_MUSIC, 1)
                        put(MediaStore.Audio.Media.IS_PENDING, 1)
                    }
                    val made = context.contentResolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                    // The same address the look for new songs uses, so it knows the file again.
                    if (made != null) return Target(Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, made.lastPathSegment), made, null)
                }.onFailure { Log.w("Lucy", "Android would not make a file in Music", it) }
                val folder = File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir, "pc").apply { mkdirs() }
                val file = File(folder, "${UUID.randomUUID()}.${name.substringAfterLast('.')}")
                return Uri.fromFile(file).let { Target(it, it, file) }
            }
        }
    }

    private companion object {
        val PAUSES = longArrayOf(10_000, 30_000, 60_000, 300_000, 900_000)
        const val LONGEST_MS = 30 * 60_000L
        const val ROOM = 200_000_000L
        val MIME = mapOf(
            "flac" to "audio/flac", "wav" to "audio/x-wav", "wave" to "audio/x-wav", "aif" to "audio/x-aiff", "aiff" to "audio/x-aiff", "aifc" to "audio/x-aiff",
            "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "m4b" to "audio/mp4", "mp4" to "audio/mp4", "ogg" to "audio/ogg", "oga" to "audio/ogg", "opus" to "audio/ogg", "aac" to "audio/aac",
        )
    }
}

/** What to tell the user when pairing fails. */
val CantPair.help get() = when (problem) {
    PairProblem.WRONG_CODE -> "That code isn't right. Check it on the PC."
    PairProblem.OLD_CODE -> "That code has run out. Make a new one on the PC."
    PairProblem.NOT_FOUND -> "Lucy can't find your PC. Both need the same Wi-Fi, and Windows must allow Lucy to use the network. If it still fails, add the address shown on the PC."
}
