package app.lucy.ui

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.lucy.LucyApp
import app.lucy.audio.AudioBus
import app.lucy.audio.PlaybackService
import app.lucy.audio.SleepTimer
import app.lucy.core.Album
import app.lucy.core.ArtColor
import app.lucy.core.Artist
import app.lucy.core.DeviceProfile
import app.lucy.core.EqPreset
import app.lucy.core.EqSettings
import app.lucy.core.LibraryFilter
import app.lucy.core.filterTracks
import kotlinx.coroutines.flow.first
import app.lucy.core.Lyrics
import app.lucy.core.needsLiningUp
import app.lucy.core.SmartPlaylist
import app.lucy.core.SongName
import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.core.VideoCandidate
import app.lucy.core.isFull
import app.lucy.core.parseVideoId
import app.lucy.core.shuffleAround
import app.lucy.data.SavedQueue
import app.lucy.data.Settings
import app.lucy.data.heardMs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Tab(val label: String) { HOME("Home"), DISCOVER("Discover"), LIBRARY("Library"), EQ("EQ"), SYNC("Sync") }

data class Now(
    val track: Track? = null,
    val mediaId: String? = null,
    val clip: Boolean = false,
    val video: Boolean = false,
    val playing: Boolean = false,
    val loading: Boolean = false,
    /** Media ids, or plain track ids in video mode. */
    val queue: List<String> = emptyList(),
    val index: Int = -1,
    val repeat: Int = Player.REPEAT_MODE_OFF,
    val shuffled: Boolean = false,
)

sealed interface LyricState {
    data object Idle : LyricState
    data object Loading : LyricState
    data object None : LyricState
    data object Offline : LyricState
    data class Ready(val lyrics: Lyrics) : LyricState
}

/** Joins the playback service, the YouTube player and the saved library into what the screens show. */
class LucyModel(application: Application) : AndroidViewModel(application) {
    val app = application as LucyApp
    val library get() = app.library
    val settings: StateFlow<Settings> get() = app.settings.state

    val now = MutableStateFlow(Now())
    val lyrics = MutableStateFlow<LyricState>(LyricState.Idle)
    val accent = MutableStateFlow(ArtColor.FALLBACK)
    val video = VideoPlayer(application) { onVideo(it) }

    // Navigation. One phone, one hand, so the state is small.
    var tab by mutableStateOf(Tab.HOME)
    /** The pages opened in the library, the visible one last. */
    var details by mutableStateOf(emptyList<Detail>())
    val detail get() = details.lastOrNull()
    var playerOpen by mutableStateOf(false)
    var panel by mutableStateOf(Panel.ART)
    var sheet by mutableStateOf<Sheet?>(null)
    /** Ids of the songs ticked in the library, or null while nothing is being selected. */
    var picked by mutableStateOf<Set<String>?>(null)
        private set
    var search by mutableStateOf("")
    /** The pages opened in Discover, the visible one last. */
    var artists by mutableStateOf(emptyList<Artist>())
    /** The sections of a search that show all they have. A new search folds them again. */
    var unfolded by mutableStateOf(emptySet<String>())
    var sharedLink by mutableStateOf<String?>(null)

    private var controller: MediaController? = null
    private var unshuffled: List<String>? = null
    private var videoQueue: List<Track> = emptyList()
    private var videoIndex = 0
    private var lyricJob: Job? = null
    private var videoJob: Job? = null
    private val waiting = ArrayList<(MediaController) -> Unit>()

    init {
        val future = MediaController.Builder(application, SessionToken(application, ComponentName(application, PlaybackService::class.java))).buildAsync()
        future.addListener({
            runCatching { future.get() }.onSuccess { c ->
                controller = c
                c.addListener(object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) = refresh()
                })
                if (c.mediaItemCount == 0) restore(c)
                waiting.forEach { it(c) }
                waiting.clear()
                refresh()
            }
        }, ContextCompat.getMainExecutor(application))
        viewModelScope.launch { app.library.store.state.collect { refresh() } }
    }

    private fun withPlayer(action: (MediaController) -> Unit) { controller?.let(action) ?: waiting.add(action) }

    /** Last session's queue comes back paused, at 0:00. */
    private fun restore(c: MediaController) {
        val q = app.queue.value
        val ids = q.mediaIds.filter { library.find(it.removePrefix(AudioBus.CLIP)) != null }
        if (ids.isEmpty()) return
        val at = q.mediaIds.getOrNull(q.index)?.let(ids::indexOf)?.coerceAtLeast(0) ?: 0
        c.setMediaItems(ids.map(::item), at, 0)
    }

    private fun item(mediaId: String) = MediaItem.Builder().setMediaId(mediaId).build()

    private fun refresh() {
        if (now.value.video) return
        val c = controller ?: return
        val id = c.currentMediaItem?.mediaId
        val track = id?.let { library.find(it.removePrefix(AudioBus.CLIP)) }
        show(
            Now(
                track, id, id?.startsWith(AudioBus.CLIP) == true, false,
                playing = c.playWhenReady && c.playbackState != Player.STATE_ENDED && c.playbackState != Player.STATE_IDLE,
                loading = c.playbackState == Player.STATE_BUFFERING && c.playWhenReady,
                queue = List(c.mediaItemCount) { c.getMediaItemAt(it).mediaId }, index = c.currentMediaItemIndex,
                repeat = c.repeatMode, shuffled = unshuffled != null,
            ),
        )
    }

    private fun show(next: Now) {
        val changed = next.mediaId != now.value.mediaId || next.video != now.value.video
        val before = now.value.track
        now.value = next
        val track = next.track
        if (track == null) { lyrics.value = LyricState.Idle; return }
        if (changed) {
            loadLyrics(track)
            tint(track)
            app.analyzer.want(track)
            next.queue.getOrNull(next.index + 1)?.let(library::find)?.let(app.analyzer::want)
        } else if (track.hasLyrics && before?.hasLyrics == false && lyrics.value !is LyricState.Ready) loadLyrics(track)
        if (!changed && (before?.coverFile != track.coverFile || before?.coverUrl != track.coverUrl)) tint(track)
    }

    private fun tint(track: Track) = viewModelScope.launch {
        val rgb = withContext(Dispatchers.IO) { Artwork.accent(app, library, track) }
        if (now.value.track?.id == track.id) accent.value = rgb
    }

    fun loadLyrics(track: Track) {
        lyricJob?.cancel()
        lyrics.value = LyricState.Loading
        // A video has times of its own, so the words wait until it is known which one plays.
        val playing = if (now.value.video) playingVideo() else null
        if (now.value.video && playing == null && video.state.value.status != VideoStatus.FAILED) return
        translation.value = emptyMap()
        lyricJob = viewModelScope.launch {
            lyrics.value = try {
                (if (playing != null) app.lyrics.forVideo(track, playing.videoId, playing.duration.toDouble()) else app.lyrics.find(track))?.let { LyricState.Ready(it) } ?: LyricState.None
            } catch (_: java.io.IOException) {
                LyricState.Offline
            }
            translate()
        }
    }

    /** Lines of the lyrics with their translation, when one is wanted. */
    val translation = MutableStateFlow<Map<String, String>>(emptyMap())
    val translating = MutableStateFlow(false)
    private var translateJob: Job? = null

    private fun translate() {
        translateJob?.cancel()
        translation.value = emptyMap()
        val track = now.value.track ?: return
        val to = app.settings.value.translateTo
        val lines = (lyrics.value as? LyricState.Ready)?.lyrics?.lines ?: return
        if (to.isEmpty()) return
        translateJob = viewModelScope.launch {
            translating.value = true
            try { translation.value = app.translator.translate(track.id, lines.map { it.text }, to) }
            catch (_: java.io.IOException) { app.message("Couldn't translate the lyrics. Check the connection.") }
            finally { translating.value = false }
        }
    }

    fun translateTo(language: String) {
        app.settings.update { it.copy(translateTo = language) }
        translate()
    }

    // ---- Playing ----

    /**
     * Plays [track] and queues the rest of [from] behind it. Songs Lucy can play in full go to her
     * own engine; a song that only exists as a clip in the catalogue opens the YouTube player.
     */
    fun play(track: Track, from: List<Track> = listOf(track)) {
        if (!track.isFull) return playVideo(track, from.filter { !it.isFull })
        val list = from.filter { it.isFull }
        library.remember(list)
        start(list.map { it.id }, list.indexOfFirst { it.id == track.id })
    }

    /** "Play … on Lucy", said to the phone. No words means anything will do. */
    fun playSaid(words: String) {
        val all = library.store.value.tracks.filter { it.isFull }
        val found = if (words.isBlank()) all.shuffled() else filterTracks(all, LibraryFilter.ALL, words)
        if (found.isNotEmpty()) return play(found[0], found.take(100))
        // Said while Lucy was closed, its screen isn't there yet to show a message.
        viewModelScope.launch { app.messages.subscriptionCount.first { it > 0 }; app.message(if (all.isEmpty()) "There are no songs in Lucy yet" else "No song in your library matches “$words”") }
    }

    fun shufflePlay(tracks: List<Track>) {
        val list = tracks.filter { it.isFull }.shuffled()
        if (list.isEmpty()) return
        library.remember(list)
        start(list.map { it.id }, 0)
    }

    /** The 30 second clip, through the EQ. */
    fun playClip(track: Track) {
        if (track.previewUrl == null) return
        library.remember(listOf(track))
        start(listOf(AudioBus.CLIP + track.id), 0)
    }

    private var starting: Job? = null

    /** The queue that is about to go, with its place, can be found again under "Earlier queues". */
    private fun keepQueue(next: List<String>) {
        val c = controller ?: return
        val ids = List(c.mediaItemCount) { c.getMediaItemAt(it).mediaId }
        if (ids.size < 2 || ids.any { it.startsWith(AudioBus.CLIP) } || ids.toSet() == next.toSet()) return
        val q = SavedQueue(java.util.UUID.randomUUID().toString(), ids, c.currentMediaItemIndex, c.currentPosition / 1000.0, System.currentTimeMillis())
        app.queues.update { it.with(q) }
    }

    /** Puts the queue as it is now with the earlier ones, where it stays until it is deleted. */
    fun keepNow() {
        keepQueue(emptyList())
        val c = controller ?: return
        val ids = List(c.mediaItemCount) { c.getMediaItemAt(it).mediaId }.toSet()
        app.queues.update { l -> l.copy(list = l.list.map { if (it.mediaIds.toSet() == ids) it.copy(kept = true) else it }) }
    }

    /** Goes on with an earlier queue at the second it had reached. */
    fun resume(q: SavedQueue) {
        val ids = q.mediaIds.filter { library.find(it)?.isFull == true }
        if (ids.isEmpty()) return app.message("Those songs are no longer here")
        val at = q.mediaIds.getOrNull(q.index)?.let(ids::indexOf) ?: -1
        start(ids, at.coerceAtLeast(0), if (at >= 0) q.position else 0.0)
        app.queues.update { l -> l.copy(list = l.list.map { if (it.id == q.id) it.copy(at = System.currentTimeMillis()) else it }) }
    }

    private fun start(ids: List<String>, index: Int, from: Double = 0.0) {
        keepQueue(ids)
        stopVideo()
        unshuffled = null
        starting?.cancel()
        starting = viewModelScope.launch {
            // Demo songs are drawn on first use: the tapped one first, the rest while it plays.
            val first = index.coerceAtLeast(0)
            val missing = ids.filter { it.startsWith("demo") && library.demoFile(it).length() == 0L }
            if (ids[first] in missing) {
                app.message("Making the demo song…")
                withContext(Dispatchers.Default) { library.ensureDemo(ids[first]) }
            }
            val waiting = missing - ids[first]
            val ready = ids - waiting.toSet()
            withPlayer { c ->
                // stop() drops every buffer of the previous song, and the position is always explicit: 0:00, except for an earlier queue.
                c.stop()
                c.setMediaItems(ready.map(::item), ready.indexOf(ids[first]), (from * 1000).toLong())
                c.prepare()
                c.play()
            }
            for (id in waiting) {
                withContext(Dispatchers.Default) { library.ensureDemo(id) }
                // Slot it in at its place, unless something else was started meanwhile.
                withPlayer { c ->
                    val queued = List(c.mediaItemCount) { c.getMediaItemAt(it).mediaId }
                    if (id !in queued && queued.isNotEmpty() && ids.containsAll(queued)) c.addMediaItem(queued.count { ids.indexOf(it) < ids.indexOf(id) }, item(id))
                }
            }
        }
    }

    fun toggle() {
        if (now.value.video) return if (now.value.playing) video.pause() else if (video.state.value.status == VideoStatus.FAILED) openVideo() else video.play()
        withPlayer { c ->
            if (now.value.playing) c.pause() else {
                val demo = c.currentMediaItem?.mediaId?.takeIf { it.startsWith("demo") && library.demoFile(it).length() == 0L }
                viewModelScope.launch {
                    if (demo != null) withContext(Dispatchers.Default) { library.ensureDemo(demo) }
                    if (c.playbackState == Player.STATE_ENDED) c.seekTo(0, 0)
                    c.prepare()
                    c.play()
                }
            }
        }
    }

    fun next() = if (now.value.video) videoStep(1) else withPlayer { it.seekToNextMediaItem() }

    /** Back to the start first; to the previous song when already there. */
    fun previous() = when {
        position() > 3 -> seek(0.0)
        now.value.video -> videoStep(-1)
        else -> withPlayer { if (it.hasPreviousMediaItem()) it.seekToPreviousMediaItem() else it.seekTo(0) }
    }

    fun seek(seconds: Double) = if (now.value.video) video.seek(seconds) else withPlayer { it.seekTo((seconds * 1000).toLong()) }
    fun position(): Double = if (now.value.video) video.position() else (controller?.currentPosition ?: 0) / 1000.0
    fun duration(): Double = if (now.value.video) video.state.value.duration.takeIf { it > 0 } ?: now.value.track?.duration ?: 0.0
    else controller?.duration?.takeIf { it != C.TIME_UNSET }?.let { it / 1000.0 } ?: if (now.value.clip) 30.0 else now.value.track?.duration ?: 0.0

    fun cycleRepeat() = withPlayer {
        it.repeatMode = when (it.repeatMode) { Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL; Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE; else -> Player.REPEAT_MODE_OFF }
    }

    fun toggleShuffle() = withPlayer { c ->
        val ids = List(c.mediaItemCount) { c.getMediaItemAt(it).mediaId }
        val current = c.currentMediaItemIndex
        val saved = unshuffled
        val order = if (saved == null) { unshuffled = ids; shuffleAround(ids, current) } else { unshuffled = null; saved.filter { it in ids } + ids.filter { it !in saved } }
        // The playing song stays in place, so the sound never stops.
        val at = order.indexOf(ids[current])
        c.removeMediaItems(current + 1, ids.size)
        c.removeMediaItems(0, current)
        c.addMediaItems(0, order.take(at).map(::item))
        c.addMediaItems(order.drop(at + 1).map(::item))
        refresh()
    }

    fun playAt(index: Int) = if (now.value.video) { videoIndex = index; openVideo() } else withPlayer { it.seekTo(index, 0); it.prepare(); it.play() }
    fun moveInQueue(from: Int, to: Int) = withPlayer { it.moveMediaItem(from, to) }
    fun removeFromQueue(index: Int) = withPlayer { it.removeMediaItem(index) }

    /** Takes songs out of the library, and out of the queue. A song without an entry could no longer be paused from here. */
    fun remove(tracks: List<Track>) {
        val ids = tracks.mapTo(HashSet()) { it.id }
        controller?.let { c -> for (i in c.mediaItemCount - 1 downTo 0) if (c.getMediaItemAt(i).mediaId.removePrefix(AudioBus.CLIP) in ids) c.removeMediaItem(i) }
        for (t in tracks) { app.downloads.cancel(t.id); library.remove(t) }
    }

    fun enqueue(tracks: List<Track>, next: Boolean) {
        val list = tracks.filter { it.isFull }
        if (list.isEmpty()) return app.message("Only full songs can be queued. Play this one with YouTube.")
        library.remember(list)
        if (now.value.video || now.value.track == null) return play(list[0], list)
        viewModelScope.launch {
            withContext(Dispatchers.Default) { list.filter { it.kind == TrackKind.DEMO }.forEach { library.ensureDemo(it.id) } }
            withPlayer { c -> if (next) c.addMediaItems(c.currentMediaItemIndex + 1, list.map { item(it.id) }) else c.addMediaItems(list.map { item(it.id) }) }
            app.message(if (next) "Plays next" else "Added to the queue")
        }
    }

    // ---- YouTube ----

    fun playVideo(track: Track, from: List<Track> = listOf(track)) {
        library.remember(from)
        videoQueue = from.ifEmpty { listOf(track) }
        videoIndex = videoQueue.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        openVideo()
        playerOpen = true
    }

    private var videoClock: Job? = null
    /** The video whose lyrics were looked up last. */
    private var lyricsOf: String? = null
    private fun playingVideo() = video.state.value.let { it.candidates.getOrNull(it.index) }

    private fun openVideo() {
        videoClock?.cancel()
        videoClock = viewModelScope.launch { while (true) { now.value.let { if (it.video && it.playing && it.track != null) app.heard(it.track, video.position()) }; delay(500) } }
        controller?.pause()
        val track = videoQueue.getOrNull(videoIndex) ?: return
        lyricsOf = null
        video.finding()
        show(Now(track, "yt:${track.id}", video = true, loading = true, queue = videoQueue.map { it.id }, index = videoIndex))
        videoJob?.cancel()
        videoJob = viewModelScope.launch {
            try {
                // A song that came from YouTube plays that very video; other uploads only stand in if it may not be embedded.
                val known = track.pageUrl?.let(::parseVideoId)?.let { VideoCandidate(it, track.title, track.artist, track.duration.toInt()) }
                val others = try { app.catalog.videos(SongName(track.artist, track.title), track.duration) } catch (e: java.io.IOException) { if (known == null) throw e else emptyList() }
                video.load(listOfNotNull(known) + others.filter { it.videoId != known?.videoId })
            } catch (e: java.io.IOException) {
                video.failed(if (e is java.net.UnknownHostException || e is java.net.ConnectException) "You're offline. YouTube needs a connection." else e.message ?: "YouTube did not answer")
            }
        }
    }

    private fun videoStep(by: Int) {
        if (videoIndex + by !in videoQueue.indices) return if (by < 0) video.seek(0.0) else video.pause()
        videoIndex += by
        openVideo()
    }

    fun stopVideo() {
        if (!now.value.video) return
        videoJob?.cancel()
        videoClock?.cancel()
        video.stop()
        now.value = Now()
        refresh()
    }

    private fun onVideo(s: VideoState) {
        if (!now.value.video) return
        // Also when YouTube refuses one upload and the next takes its place.
        val id = s.candidates.getOrNull(s.index)?.videoId
        if (id != null && id != lyricsOf || id == null && s.status == VideoStatus.FAILED) { lyricsOf = id; now.value.track?.let(::loadLyrics) }
        if (s.status == VideoStatus.ENDED) {
            // After the last video nothing plays any more, so the screen may switch off.
            now.value = now.value.copy(playing = false, loading = false)
            return if (videoIndex + 1 in videoQueue.indices) videoStep(1) else Unit
        }
        now.value = now.value.copy(playing = s.status == VideoStatus.PLAYING, loading = s.status == VideoStatus.FINDING || s.status == VideoStatus.BUFFERING)
    }

    fun openInYouTubeMusic(track: Track) = view("https://music.youtube.com/search?q=${Uri.encode("${track.artist} ${track.title}")}")
    fun view(url: String) {
        runCatching { app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { app.message("No app on this phone can open that link") }
    }

    // ---- Lyrics ----

    private fun timingId(n: Now) = if (n.video) timingKey(n) else n.mediaId!!

    /** What a correction belongs to. Each video of a song has its own, apart from the file on the phone. */
    fun timingKey(n: Now): String = if (n.video) "yt:" + (playingVideo()?.videoId ?: n.track?.id) else n.track?.id.orEmpty()

    fun lyricTime(position: Double): Double = now.value.let { if (it.track == null) 0.0 else app.timing(timingId(it)).lyricTime(position) }

    /** True until someone has tapped the line they hear: for a clip, and for a file of another length than the lyrics were made for. */
    fun needsTap(n: Now, l: Lyrics, s: Settings): Boolean {
        val track = n.track ?: return false
        return if (n.clip) track.id !in s.clipStarts else l.needsLiningUp(if (n.video) video.state.value.duration else track.duration) && timingKey(n) !in s.nudges && (n.video || library.find(track.id)?.shiftHeard != true)
    }

    /** Makes a line the current one, wherever the song is now. */
    fun lineUp(time: Double) {
        val n = now.value
        val track = n.track ?: return
        if (n.clip) return tapLine(time)
        // Zero would mean that nothing was lined up.
        val ms = app.timing(timingId(n)).nudgeFor(time, position()).coerceIn(-MAX_NUDGE, MAX_NUDGE).let { if (it == 0) 1 else it }
        app.settings.update { it.copy(nudges = it.nudges + (timingKey(n) to ms)) }
    }

    /** In a clip the tapped line becomes the current one; anywhere else playback jumps to it. */
    fun tapLine(time: Double) {
        val n = now.value
        val track = n.track ?: return
        val shown = (lyrics.value as? LyricState.Ready)?.lyrics
        if (!n.clip && shown != null && needsTap(n, shown, app.settings.value)) return lineUp(time)
        if (n.clip) app.settings.update { it.copy(clipStarts = it.clipStarts + (track.id to app.timing(n.mediaId!!).aligned(time, position()).clipStart)) }
        else seek(app.timing(timingId(n)).seekFor(time))
    }

    /** What Lucy worked out by listening. A correction by hand starts from there and takes its place. */
    fun heardMs(key: String) = library.find(key)?.heardMs ?: 0

    fun nudge(key: String, by: Int?) = app.settings.update {
        val own = heardMs(key)
        val v = if (by == null) own else ((it.nudges[key] ?: own) + by).coerceIn(-MAX_NUDGE, MAX_NUDGE)
        it.copy(nudges = if (v == own) it.nudges - key else it.nudges + (key to v))
    }

    // ---- Selecting ----

    fun pick(id: String) { picked = picked?.let { if (id in it) it - id else it + id } }
    /** Starts selecting. After that it ticks the whole list, and then clears it. */
    fun pickAll(tracks: List<Track>) {
        val ids = tracks.mapTo(LinkedHashSet()) { it.id }
        picked = when { picked == null -> emptySet(); picked!!.containsAll(ids) -> picked!! - ids; else -> picked!! + ids }
    }
    fun startPicking(track: Track) { picked = setOf(track.id) }
    fun stopPicking() { picked = null }

    // ---- Sound ----

    /** Makes a sound of its own for one pair of headphones, used by itself whenever they connect. */
    fun saveHeadphones(name: String, hint: String, eq: EqSettings) {
        val id = "own-${System.currentTimeMillis()}"
        val out = app.output.current
        val device = out.name.takeIf { out.profileId != "speaker" }
        val title = name.trim().ifEmpty { device ?: "My earphones" }
        app.settings.update { s ->
            s.copy(
                customPresets = s.customPresets + EqPreset(id, title, eq, custom = true),
                profiles = s.profiles.map { if (device != null && it.device == device) it.copy(device = null) else it } + DeviceProfile(id, title, hint, id, latencyMs = if (device == null) 0 else s.profile.latencyMs, device = device),
                activeProfile = id, tuned = true,
            )
        }
    }
    /** A sound made while its earphones were not connected learns their name the first time it is picked for them. */
    fun chooseProfile(p: DeviceProfile) {
        val out = app.output.current
        if (p.id.startsWith("own-") && p.device == null && out.profileId != "speaker")
            app.settings.update { s -> s.copy(profiles = s.profiles.map { if (it.id == p.id) it.copy(device = out.name, latencyMs = if (it.latencyMs > 0) it.latencyMs else s.profiles.firstOrNull { k -> k.id == out.profileId }?.latencyMs ?: 0) else if (it.device == out.name) it.copy(device = null) else it }) }
        app.useProfile(p.id)
    }
    fun deleteProfile(id: String) {
        app.settings.update { s -> s.copy(profiles = s.profiles.filter { it.id != id }) }
        app.useProfile(app.profileFor(app.output.current))
    }

    fun setEq(eq: EqSettings) = app.settings.update { s -> s.withProfile { it.copy(eq = eq) } }
    fun usePreset(id: String) = app.settings.update { s -> s.withProfile { it.copy(presetId = id, eq = null) } }
    fun savePreset(name: String) = app.settings.update { s ->
        val p = EqPreset("own-${System.currentTimeMillis()}", name.trim().ifEmpty { "My preset" }, s.eq, custom = true)
        s.copy(customPresets = s.customPresets + p).withProfile { it.copy(presetId = p.id, eq = null) }
    }
    fun deletePreset(id: String) = app.settings.update { s ->
        val eq = s.preset(id).eq
        s.copy(customPresets = s.customPresets.filter { it.id != id }, profiles = s.profiles.map { if (it.presetId == id) it.copy(presetId = "flat", eq = it.eq ?: eq) else it })
    }

    fun sleepIn(minutes: Int?) { app.bus.sleep.value = minutes?.let { SleepTimer(SystemClock.elapsedRealtime() + it * 60_000L, false) } }
    fun sleepAtEnd() { app.bus.sleep.value = SleepTimer(null, true) }

    fun open(artist: Artist) { if (artists.lastOrNull()?.id != artist.id) artists = artists + artist; tab = Tab.DISCOVER }
    fun open(album: Album) = open(Detail.OfAlbum(album.key))
    /** Opens a page on top of the one that is shown. */
    fun open(d: Detail) { if (details.lastOrNull() != d) details = details + d; tab = Tab.LIBRARY }
    fun back() { details = details.dropLast(1) }

    override fun onCleared() {
        video.release()
        controller?.release()
    }
}

sealed interface Detail {
    data class OfAlbum(val key: String) : Detail
    data class OfPlaylist(val id: String) : Detail
    data class Smart(val kind: app.lucy.core.LibraryFilter) : Detail
    data class OfMix(val id: String) : Detail
    data class OfMood(val mood: app.lucy.core.Mood) : Detail
    data class OfRules(val id: String) : Detail
    data class OfArtist(val key: String) : Detail
    data class OfGenre(val key: String) : Detail
    data class OfFolder(val key: String) : Detail
    data object Stats : Detail
}

/** Ten minutes, in milliseconds: enough for any intro. */
private const val MAX_NUDGE = 600_000

enum class Panel { ART, LYRICS, QUEUE }

sealed interface Sheet {
    data class TrackMenu(val track: Track, val playlistId: String? = null, /** Opened from the player. */ val playing: Boolean = false) : Sheet
    data class AddTo(val tracks: List<Track>) : Sheet
    data class Covers(val track: Track) : Sheet
    data class Edit(val tracks: List<Track>) : Sheet
    /** Null makes a new one. */
    data class Rules(val list: SmartPlaylist?) : Sheet
    data object Queues : Sheet
    data object Earphones : Sheet
    data object Tune : Sheet
    data object Cast : Sheet
    data object Speed : Sheet
    data object Translate : Sheet
    data object Devices : Sheet
    data object Sleep : Sheet
    data object LockScreen : Sheet
    data object AddMusic : Sheet
    data object Removed : Sheet
}
