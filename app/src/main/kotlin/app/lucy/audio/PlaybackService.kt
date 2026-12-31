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
import androidx.media3.session.MediaSessionService
import app.lucy.LucyApp
import app.lucy.MainActivity
import app.lucy.R
import app.lucy.core.Lyrics
import app.lucy.core.needsLiningUp
import app.lucy.core.activeLine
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
class PlaybackService : MediaSessionService() {
    private val app get() = application as LucyApp
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var players: CrossfadePlayers
    private var session: MediaSession? = null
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
        players = CrossfadePlayers({ buildPlayer(this, app.bus) }, ::crossfadeSeconds) { player ->
            // The new player announces itself to the lock screen, the interface and Bluetooth.
            attach(player)
            session?.player = player
        }
        attach(players.active)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaSession.Builder(this, players.active).setCallback(Callback()).setSessionActivity(open).build()
        setMediaNotificationProvider(DefaultMediaNotificationProvider(this).apply { setSmallIcon(R.drawable.ic_notification) })
        scope.launch {
            app.settings.state.collectLatest { s ->
                applyVolume()
                if (players.ownsFocus == s.playOverOthers) players.ownsFocus = !s.playOverOthers
                if (!s.lockScreenLyrics) showLine(NONE)
            }
        }
        scope.launch { app.library.store.state.collectLatest { refreshArt() } }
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
            if (isPlaying) { failures = 0; ticker = scope.launch { while (true) { tick(); delay(100) } } } else saveQueue()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            shownLine = NONE
            loadLyrics(mediaItem?.mediaId)
            saveQueue()
            mediaItem?.let { restoreTitles(exceptIndex = players.active.currentMediaItemIndex) }
            refreshArt()
            val timer = app.bus.sleep.value
            if (timer?.endOfTrack == true && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) endSleep()
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) saveQueue()
        }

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
    }

    private fun crossfadeSeconds(from: String?, to: String?): Int {
        val s = app.settings.value
        val a = app.library.find(from.orEmpty().removePrefix(AudioBus.CLIP))
        val b = app.library.find(to.orEmpty().removePrefix(AudioBus.CLIP))
        val sleepAtEnd = app.bus.sleep.value?.endOfTrack == true
        return if (sleepAtEnd || s.gaplessAlbums && sameAlbum(a, b)) 0 else s.crossfadeSeconds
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
        if (!clip && lyricsNeedTap && lyricsFor!! !in s.nudges) return showLine(NONE)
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
        val text = lyrics?.lines?.getOrNull(line)?.text.orEmpty()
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
        val p = players.active
        val ids = List(p.mediaItemCount) { p.getMediaItemAt(it).mediaId }
        val state = QueueState(ids, p.currentMediaItemIndex)
        if (ids.isNotEmpty()) app.queue.update { state }
    }

    private fun resolve(items: List<MediaItem>): List<MediaItem> = items.mapNotNull { item ->
        val clip = item.mediaId.startsWith(AudioBus.CLIP)
        app.library.find(item.mediaId.removePrefix(AudioBus.CLIP))?.let { mediaItem(app.library, it, clip) }
    }

    private inner class Callback : MediaSession.Callback {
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
        scope.cancel()
        session?.release()
        session = null
        players.release()
        super.onDestroy()
    }

    private companion object {
        const val NONE = -2
        const val SLEEP_FADE_MS = 12_000
        const val OUTPUT_LAG_SECONDS = 0.3
    }
}
