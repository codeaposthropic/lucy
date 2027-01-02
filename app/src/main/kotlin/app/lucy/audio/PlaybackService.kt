@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.lucy.audio

import android.app.PendingIntent
import android.content.Intent
import android.media.AudioManager
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.LibraryResult
import androidx.media3.session.SessionError
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.SessionAvailabilityListener
import androidx.media3.common.PlaybackParameters
import app.lucy.core.TrackKind
import app.lucy.core.dsp.BeatMatch
import app.lucy.core.dsp.beatMatch
import app.lucy.core.isFull
import app.lucy.core.similarTo
import app.lucy.data.Net
import com.google.android.gms.cast.framework.CastContext
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlin.math.pow
import app.lucy.LucyApp
import app.lucy.MainActivity
import app.lucy.R
import app.lucy.core.Lyrics
import app.lucy.core.needsLiningUp
import app.lucy.core.activeLine
import app.lucy.core.romanise
import app.lucy.core.dsp.volumeToGain
import app.lucy.core.sameAlbum
import app.lucy.data.QueueState
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Keeps music going with the app closed or the screen locked, and feeds the lock screen. */
class PlaybackService : MediaLibraryService() {
    private val app get() = application as LucyApp
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var players: CrossfadePlayers
    private var session: MediaLibrarySession? = null
    private val tree by lazy { BrowseTree(app) }
    /** The TV or speaker, while one is connected. */
    private var remote: CastPlayer? = null
    private var casting = false
    private var ticker: Job? = null
    private var lyrics: Lyrics? = null
    private var lyricsFor: String? = null
    private var lyricsNeedTap = false
    private var shownLine: Int = NONE
    private var pausedForCall = false
    private var sleepFade = 1f
    private var failures = 0

    override fun onCreate() {
        super.onCreate()
        players = CrossfadePlayers({ buildPlayer(this, app.bus) }, ::crossfadeSeconds, ::beatsOf) { player ->
            // The new player announces itself to the lock screen, the interface and Bluetooth.
            attach(player)
            session?.player = player
        }
        attach(players.active)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaLibrarySession.Builder(this, players.active, Callback()).setSessionActivity(open).build()
        setMediaNotificationProvider(DefaultMediaNotificationProvider(this).apply { setSmallIcon(R.drawable.ic_notification) })
        scope.launch {
            app.settings.state.collectLatest { s ->
                applyVolume()
                if (players.ownsFocus == s.playOverOthers) players.ownsFocus = !s.playOverOthers
                if (!s.lockScreenLyrics) showLine(NONE)
                val speed = PlaybackParameters(s.speed.coerceIn(0.5f, 2f), 2f.pow(s.pitch.coerceIn(-6f, 6f) / 12))
                if (players.parameters != speed) players.parameters = speed
            }
        }
        scope.launch { app.library.store.state.collectLatest { refreshArt() } }
        app.cast.whenReady { c -> if (session != null) watchCast(c) }
    }

    // ---- TVs and speakers ----

    private fun watchCast(c: CastContext) {
        val p = app.cast.player(c)
        remote = p
        p.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) { if (casting) app.widget.show(trackOf(p.currentMediaItem), p.isPlaying) }
            override fun onPlayerError(error: PlaybackException) { app.message("The TV or speaker can't play this song.") }
        })
        p.setSessionAvailabilityListener(object : SessionAvailabilityListener {
            override fun onCastSessionAvailable() = moveTo(p, c.sessionManager.currentCastSession?.castDevice?.friendlyName ?: "your device")
            override fun onCastSessionUnavailable() = comeBack(p)
        })
        if (p.isCastSessionAvailable) moveTo(p, c.sessionManager.currentCastSession?.castDevice?.friendlyName ?: "your device")
    }

    /** Hands the queue over at the second it has reached. */
    private fun moveTo(p: CastPlayer, name: String) {
        if (casting) return
        val from = players.active
        val all = List(from.mediaItemCount) { from.getMediaItemAt(it) }
        // Songs a TV can't decode stay out, or it would stop at each of them.
        val fit = all.withIndex().filter { (_, m) -> trackOf(m)?.let(::castType) != null }
        if (fit.size < all.size) app.message(if (all.size - fit.size == 1) "1 song stays out, because TVs can't play Apple Lossless or AIFF." else "${all.size - fit.size} songs stay out, because TVs can't play Apple Lossless or AIFF.")
        val at = fit.indexOfFirst { it.index >= from.currentMediaItemIndex }.coerceAtLeast(0)
        val same = fit.getOrNull(at)?.index == from.currentMediaItemIndex
        val play = from.playWhenReady
        val position = if (same) from.currentPosition else 0
        from.pause()
        casting = true
        app.cast.playingOn.value = name
        if (fit.isNotEmpty()) { p.setMediaItems(fit.map { it.value }, at, position); p.playWhenReady = play; p.prepare() }
        session?.player = p
        ticker?.cancel()
        ticker = scope.launch {
            while (true) { trackOf(p.currentMediaItem)?.let { if (p.isPlaying) app.heard(it, p.currentPosition / 1000.0) }; delay(500) }
        }
    }

    private fun comeBack(p: CastPlayer) {
        if (!casting) return
        casting = false
        app.cast.playingOn.value = null
        ticker?.cancel()
        val to = players.active
        val id = p.currentMediaItem?.mediaId
        val at = (0 until to.mediaItemCount).firstOrNull { to.getMediaItemAt(it).mediaId == id }
        if (at != null) to.seekTo(at, p.currentPosition)
        to.prepare()
        session?.player = to
        app.cast.server.stop()
    }

    private fun trackOf(item: MediaItem?) = item?.let { app.library.find(it.mediaId.removePrefix(AudioBus.CLIP)) }

    // ---- What comes after the queue ----

    private var adding: Job? = null

    /** At the last song, similar ones are added behind it. */
    private fun goOn() {
        val p = players.active
        if (!app.settings.value.autoplay || casting || adding?.isActive == true || p.mediaItemCount == 0 || p.hasNextMediaItem() || p.repeatMode != Player.REPEAT_MODE_OFF || app.bus.sleep.value?.endOfTrack == true) return
        val ids = List(p.mediaItemCount) { p.getMediaItemAt(it).mediaId }
        val last = ids.takeLast(5).filter { !it.startsWith(AudioBus.CLIP) }.mapNotNull(app.library::find)
        if (last.isEmpty() || ids.last().startsWith(AudioBus.CLIP) || last.last().kind == TrackKind.DEMO) return
        adding = scope.launch {
            val more = withContext(Dispatchers.Default) {
                val recent = ids.takeLast(200).toHashSet()
                val own = similarTo(last, app.library.store.value.tracks, recent, app.listening.value, MORE)
                // A small library is filled up with free songs, which need a connection.
                val free = if (own.size >= MORE || app.covers.net.value == Net.NONE || app.covers.net.value == Net.METERED && !app.settings.value.coversOnMobile) emptyList()
                else try { app.catalog.freeTrending(null).filter { it.isFull && it.id !in recent }.shuffled().take(MORE - own.size) } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
                own + free
            }
            app.library.remember(more)
            // Something else may have been queued in the meantime.
            if (more.isEmpty() || p !== players.active || p.hasNextMediaItem() || p.mediaItemCount != ids.size) return@launch
            p.addMediaItems(resolve(more.map { MediaItem.Builder().setMediaId(it.id).build() }))
        }
    }

    /** Songs join the queue with the cover they had then. One found later is filled in here. */
    private fun refreshArt() {
        val p = players.active
        val at = p.currentMediaItemIndex
        for (i in at - 1..at + 1) {
            if (i !in 0 until p.mediaItemCount) continue
            val item = p.getMediaItemAt(i)
            val uri = app.library.artworkUri(app.library.find(item.mediaId.removePrefix(AudioBus.CLIP)) ?: continue)
            if (uri != item.mediaMetadata.artworkUri) p.replaceMediaItem(i, item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon().setArtworkUri(uri).build()).build())
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            ticker?.cancel()
            if (casting) return
            app.widget.show(trackOf(players.active.currentMediaItem), isPlaying)
            if (isPlaying) {
                failures = 0
                // A timer that ran out while the music was paused has done its work. It must not stop the next song.
                app.bus.sleep.value?.endsAt?.let { if (SystemClock.elapsedRealtime() - it > 5_000) app.bus.sleep.value = null }
                goOn()
                ticker = scope.launch { while (true) { tick(); delay(100) } }
            } else saveQueue()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            shownLine = NONE
            loadLyrics(mediaItem?.mediaId)
            saveQueue()
            mediaItem?.let { restoreTitles(exceptIndex = players.active.currentMediaItemIndex) }
            refreshArt()
            app.widget.show(trackOf(mediaItem), players.active.playWhenReady)
            goOn()
            val timer = app.bus.sleep.value
            if (timer?.endOfTrack == true && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) endSleep()
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) saveQueue()
        }

        override fun onRepeatModeChanged(repeatMode: Int) = goOn()

        override fun onPlayerError(error: PlaybackException) {
            val p = players.active
            app.message("Can't play ${app.library.find(p.currentMediaItem?.mediaId.orEmpty().removePrefix(AudioBus.CLIP))?.title ?: "this track"}. " + reason(error))
            // Step over a broken or missing file, but do not race through a whole folder of them.
            if (++failures <= 5 && p.hasNextMediaItem()) { p.seekToNextMediaItem(); p.prepare(); p.play() } else p.stop()
        }
    }

    private fun reason(e: PlaybackException) = when (e.errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "You're offline."
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND, PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> "The file moved or was deleted. Import its folder again."
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "The service refused it."
        else -> "The file may be damaged."
    }

    private var attached: Player? = null
    private fun attach(player: Player) {
        attached?.removeListener(listener)
        attached = player
        player.addListener(listener)
        if (session != null) {
            shownLine = NONE
            loadLyrics(player.currentMediaItem?.mediaId)
            listener.onIsPlayingChanged(true)
        }
    }

    private fun tick() {
        val p = players.active
        players.tick()
        app.bus.lagFrames = (app.bus.tap.sampleRate * OUTPUT_LAG_SECONDS).toInt()
        watchCalls(p)
        sleepTick(p)
        lyricTick(p)
        trackOf(p.currentMediaItem)?.let { if (!p.currentMediaItem!!.mediaId.startsWith(AudioBus.CLIP)) app.heard(it, p.currentPosition / 1000.0) }
    }

    private fun beatsOf(from: String?, to: String?, position: Double): BeatMatch? {
        if (!app.settings.value.beatMatch) return null
        val a = app.library.find(from.orEmpty()) ?: return null
        val b = app.library.find(to.orEmpty()) ?: return null
        return beatMatch(a.bpm, a.beat, position, b.bpm, b.beat)
    }

    private fun crossfadeSeconds(from: String?, to: String?): Int {
        val s = app.settings.value
        val a = app.library.find(from.orEmpty().removePrefix(AudioBus.CLIP))
        val b = app.library.find(to.orEmpty().removePrefix(AudioBus.CLIP))
        val sleepAtEnd = app.bus.sleep.value?.endOfTrack == true
        return if (sleepAtEnd || s.gaplessAlbums && sameAlbum(a, b)) 0 else if (s.beatMatch) s.crossfadeSeconds.coerceAtLeast(BEAT_FADE) else s.crossfadeSeconds
    }

    // With "play over other apps" on there is no audio focus, so calls are watched for directly.
    private fun watchCalls(p: Player) {
        if (!app.settings.value.playOverOthers) return
        val mode = getSystemService(AudioManager::class.java).mode
        if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_RINGTONE) {
            pausedForCall = true
            p.pause()
            scope.launch {
                val audio = getSystemService(AudioManager::class.java)
                while (audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_RINGTONE) delay(1000)
                if (pausedForCall) { pausedForCall = false; players.active.play() }
            }
        }
    }

    private fun sleepTick(p: Player) {
        val timer = app.bus.sleep.value
        val left = when {
            timer == null -> Long.MAX_VALUE
            timer.endOfTrack -> if (p.duration == C.TIME_UNSET) Long.MAX_VALUE else p.duration - p.currentPosition
            else -> timer.endsAt!! - SystemClock.elapsedRealtime()
        }
        val fade = (left / SLEEP_FADE_MS.toFloat()).coerceIn(0f, 1f)
        if (fade != sleepFade) { sleepFade = fade; applyVolume() }
        if (timer != null && left <= (if (timer.endOfTrack) 120 else 0)) endSleep()
    }

    private fun endSleep() {
        app.bus.sleep.value = null
        players.active.pause()
        sleepFade = 1f
        applyVolume()
    }

    private fun applyVolume() { players.master = volumeToGain(app.settings.value.volume) * sleepFade * sleepFade }

    private fun loadLyrics(mediaId: String?) {
        lyrics = null
        lyricsFor = mediaId
        if (mediaId != null) app.listener.started(mediaId)
        if (mediaId == null || !app.settings.value.lockScreenLyrics) return
        val track = app.library.find(mediaId.removePrefix(AudioBus.CLIP)) ?: return
        scope.launch {
            val found = runCatching { app.lyrics.find(track) }.getOrNull()
            if (lyricsFor == mediaId) {
                lyrics = found?.takeIf { it.synced }
                lyricsNeedTap = found?.needsLiningUp(track.duration) == true
            }
        }
    }

    private fun lyricTick(p: Player) {
        val s = app.settings.value
        val lines = lyrics?.lines ?: return
        if (!s.lockScreenLyrics || lyricsFor != p.currentMediaItem?.mediaId) return
        val clip = lyricsFor!!.startsWith(AudioBus.CLIP)
        // Without knowing which line is being sung, the title stays the title.
        if (!clip && lyricsNeedTap && lyricsFor!! !in s.nudges && app.library.find(lyricsFor!!)?.shiftHeard != true) return showLine(NONE)
        if (clip && lyricsFor!!.removePrefix(AudioBus.CLIP) !in s.clipStarts) return
        showLine(activeLine(lines, app.timing(lyricsFor!!).lyricTime(p.currentPosition / 1000.0)))
    }

    /** The current line takes the title row on the lock screen; song and artist move below it. */
    private fun showLine(line: Int) {
        if (line == shownLine) return
        val p = players.active
        val item = p.currentMediaItem ?: return
        val clip = item.mediaId.startsWith(AudioBus.CLIP)
        val track = app.library.find(item.mediaId.removePrefix(AudioBus.CLIP)) ?: return
        val text = lyrics?.lines?.getOrNull(line)?.text.orEmpty().let { if (app.settings.value.latinLyrics) romanise(it) else it }
        shownLine = line
        val base = metadata(app.library, track, clip)
        val meta = if (text.isEmpty()) base else base.buildUpon().setTitle(text).setArtist("${track.title} · ${track.artist}").build()
        if (meta.title.toString() == item.mediaMetadata.title.toString() && meta.artist.toString() == item.mediaMetadata.artist.toString()) return
        // Same address, new words: Media3 updates this in place without touching the audio.
        p.replaceMediaItem(p.currentMediaItemIndex, item.buildUpon().setMediaMetadata(meta).build())
    }

    private fun restoreTitles(exceptIndex: Int) {
        val p = players.active
        for (i in listOf(exceptIndex - 1, exceptIndex + 1)) {
            if (i !in 0 until p.mediaItemCount) continue
            val item = p.getMediaItemAt(i)
            val track = app.library.find(item.mediaId.removePrefix(AudioBus.CLIP)) ?: continue
            if (item.mediaMetadata.title.toString() != track.title)
                p.replaceMediaItem(i, item.buildUpon().setMediaMetadata(metadata(app.library, track, item.mediaId.startsWith(AudioBus.CLIP))).build())
        }
    }

    private fun saveQueue() {
        if (casting) return
        val p = players.active
        val ids = List(p.mediaItemCount) { p.getMediaItemAt(it).mediaId }
        val state = QueueState(ids, p.currentMediaItemIndex)
        if (ids.isNotEmpty()) app.queue.update { state }
    }

    private fun resolve(items: List<MediaItem>): List<MediaItem> = items.mapNotNull { item ->
        val clip = item.mediaId.startsWith(AudioBus.CLIP)
        app.library.find(item.mediaId.substringAfterLast('|').removePrefix(AudioBus.CLIP))?.let { mediaItem(app.library, it, clip) }
    }

    private inner class Callback : MediaLibrarySession.Callback {
        override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?) = Futures.immediateFuture(LibraryResult.ofItem(tree.root, params))

        override fun onGetItem(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String): ListenableFuture<LibraryResult<MediaItem>> =
            work { tree.item(mediaId)?.let { LibraryResult.ofItem(it, null) } ?: LibraryResult.ofError(SessionError.ERROR_BAD_VALUE) }

        override fun onGetChildren(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String, page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
            work { tree.children(parentId)?.let { LibraryResult.ofItemList(it.page(page, pageSize), params) } ?: LibraryResult.ofError(SessionError.ERROR_BAD_VALUE) }

        override fun onSearch(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, params: LibraryParams?): ListenableFuture<LibraryResult<Void>> {
            scope.launch { val n = withContext(Dispatchers.Default) { tree.results(query).size }; session.notifySearchResultChanged(browser, query, n, params) }
            return Futures.immediateFuture(LibraryResult.ofVoid(params))
        }

        override fun onGetSearchResult(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
            work { LibraryResult.ofItemList(tree.results(query).page(page, pageSize), params) }

        /** Big libraries take a moment to sort, which must not hold up the sound. */
        private fun <T : Any> work(find: () -> T): ListenableFuture<T> = SettableFuture.create<T>().also { f -> scope.launch { try { f.set(withContext(Dispatchers.Default) { find() }) } catch (e: Exception) { f.setException(e) } } }
        private fun List<MediaItem>.page(page: Int, size: Int): List<MediaItem> = (page.toLong() * size).let { from -> if (from >= this.size) emptyList() else subList(from.toInt(), minOf(from + size, this.size.toLong()).toInt()) }

        /** In the car one song is tapped, or something is said. Both should fill the queue. */
        override fun onSetMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val one = mediaItems.singleOrNull()
            val said = one?.requestMetadata?.searchQuery
            val (songs, at) = (if (one == null) null else if (said != null) (if (said.isBlank()) app.library.store.value.tracks.filter { it.isFull }.shuffled() else tree.search(said)) to 0 else tree.queue(one.mediaId))
                ?: return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
            return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(resolve(songs.map { MediaItem.Builder().setMediaId(it.id).build() }), at.coerceAtMost((songs.size - 1).coerceAtLeast(0)), 0))
        }

        // Controllers send ids only; addresses are filled in here.
        override fun onAddMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: List<MediaItem>): ListenableFuture<List<MediaItem>> =
            Futures.immediateFuture(resolve(mediaItems))

        /** Play pressed on a headset or in quick settings while Lucy is closed: last queue, from 0:00. */
        override fun onPlaybackResumption(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, isForPlayback: Boolean): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val q = app.queue.value
            val items = resolve(q.mediaIds.map { MediaItem.Builder().setMediaId(it).build() })
            return if (items.isEmpty()) Futures.immediateFailedFuture(IllegalStateException("Nothing to resume"))
            else Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(items, q.index.coerceIn(items.indices), 0))
        }
    }

    override fun onDestroy() {
        app.queue.write()
        app.widget.show(null, false)
        scope.cancel()
        remote?.let { it.setSessionAvailabilityListener(null); it.release() }
        app.cast.playingOn.value = null
        app.cast.server.stop()
        session?.release()
        session = null
        players.release()
        super.onDestroy()
    }

    private companion object {
        const val NONE = -2
        /** Songs added at a time when the queue ends. */
        const val MORE = 10
        /** Seconds, unless a longer crossfade is set. */
        const val BEAT_FADE = 8
        const val SLEEP_FADE_MS = 12_000
        const val OUTPUT_LAG_SECONDS = 0.3
    }
}
