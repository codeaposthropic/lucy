@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.lucy.audio

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Two players that take turns. Within one player Media3 joins tracks sample-accurately, which is the
 * gapless path. A crossfade starts the next track on the other player, fades both, and makes that
 * player the active one. The outgoing player is never touched until it has faded out.
 */
class CrossfadePlayers(
    build: () -> ExoPlayer,
    private val seconds: (from: String?, to: String?) -> Int,
    private val onSwap: (ExoPlayer) -> Unit,
) {
    var active = build()
        private set
    private var spare = build()
    private var preparedFor: Any? = null
    private var fadeStart = 0L
    private var fadeMs = 0L
    private val handler = Handler(Looper.getMainLooper())

    /** Volume slider and sleep fade together. */
    var master = 1f
        set(value) { field = value; if (!fading) active.volume = value }
    var ownsFocus = true
        set(value) { field = value; if (active.audioAttributes != null) active.setAudioAttributes(LUCY_AUDIO, value) }
    val fading get() = fadeMs > 0

    private val guard = object : Player.Listener {
        override fun onTimelineChanged(timeline: Timeline, reason: Int) { if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED && !fading) dropPrepared() }
        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) { if (reason == Player.DISCONTINUITY_REASON_SEEK) { if (fading) finish() else dropPrepared() } }
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { if (!playWhenReady && fading) finish() }
    }

    init {
        active.setAudioAttributes(LUCY_AUDIO, ownsFocus)
        active.addListener(guard)
    }

    /** Call about ten times a second while playing. */
    fun tick() {
        if (fading || !active.isPlaying || active.repeatMode == Player.REPEAT_MODE_ONE) return
        val next = active.nextMediaItemIndex
        val duration = active.duration
        if (next == C.INDEX_UNSET || next == active.currentMediaItemIndex || duration == C.TIME_UNSET) return
        val fade = seconds(active.currentMediaItem?.mediaId, active.getMediaItemAt(next).mediaId) * 1000L
        if (fade <= 0 || duration < fade * 5 / 2) return
        val left = duration - active.currentPosition
        val key = active.currentMediaItemIndex to active.currentMediaItem?.mediaId
        if (left < fade + 6000 && preparedFor != key) {
            spare.setMediaItems(List(active.mediaItemCount) { active.getMediaItemAt(it) }, next, 0)
            spare.repeatMode = active.repeatMode
            spare.volume = 0f
            spare.playWhenReady = false
            spare.prepare()
            preparedFor = key
        }
        if (left <= fade && preparedFor == key && spare.playbackState == Player.STATE_READY) start(left)
    }

    private fun start(ms: Long) {
        val old = active
        val new = spare
        fadeMs = ms.coerceAtLeast(200)
        fadeStart = SystemClock.elapsedRealtime()
        old.pauseAtEndOfMediaItems = true
        old.removeListener(guard)
        new.play()
        active = new
        spare = old
        preparedFor = null
        // Hand audio focus over in this order, so losing it cannot pause the new track.
        old.setAudioAttributes(LUCY_AUDIO, false)
        new.setAudioAttributes(LUCY_AUDIO, ownsFocus)
        new.addListener(guard)
        onSwap(new)
        ramp()
    }

    private fun ramp() {
        if (!fading) return
        val t = ((SystemClock.elapsedRealtime() - fadeStart).toFloat() / fadeMs).coerceIn(0f, 1f)
        // Equal power: the sum keeps the same loudness all the way across.
        active.volume = master * sin(t * PI / 2).toFloat()
        spare.volume = master * cos(t * PI / 2).toFloat()
        if (t >= 1f) finish() else handler.postDelayed(::ramp, 20)
    }

    private fun finish() {
        if (!fading) return
        fadeMs = 0
        active.volume = master
        spare.pauseAtEndOfMediaItems = false
        dropSpare()
    }

    private fun dropPrepared() { if (preparedFor != null) dropSpare() }

    private fun dropSpare() {
        preparedFor = null
        spare.stop()
        spare.clearMediaItems()
    }

    fun release() {
        handler.removeCallbacksAndMessages(null)
        active.release()
        spare.release()
    }
}
