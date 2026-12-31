@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.lucy.audio

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import app.lucy.core.dsp.BeatMatch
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
    /** How to join two songs on the beat, given where the old one is. Null for a plain crossfade. */
    private val match: (from: String?, to: String?, position: Double) -> BeatMatch?,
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

    /** The speed and pitch the listener chose. */
    var parameters: PlaybackParameters = PlaybackParameters.DEFAULT
        set(value) { field = value; if (!bending) active.playbackParameters = value; if (!fading) spare.playbackParameters = value }
    /** A joined song still runs at the speed of the one before it. */
    private var bending = false
    private var plan: BeatMatch? = null
    private var starting = false

    private val guard = object : Player.Listener {
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            // New words on the lock screen replace the item too, and the songs stay the same.
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED && !fading && ids(active) != ids(spare)) dropPrepared()
        }
        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) { if (reason == Player.DISCONTINUITY_REASON_SEEK) { if (fading) finish() else dropPrepared() } }
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { if (!playWhenReady && fading) finish() }
    }

    init {
        active.setAudioAttributes(LUCY_AUDIO, ownsFocus)
        active.addListener(guard)
    }

    private fun ids(p: Player) = List(p.mediaItemCount) { p.getMediaItemAt(it).mediaId }

    /** Call about ten times a second while playing. */
    fun tick() {
        if (starting || fading || !active.isPlaying || active.repeatMode == Player.REPEAT_MODE_ONE) return
        val next = active.nextMediaItemIndex
        val duration = active.duration
        if (next == C.INDEX_UNSET || next == active.currentMediaItemIndex || duration == C.TIME_UNSET) return
        val fade = seconds(active.currentMediaItem?.mediaId, active.getMediaItemAt(next).mediaId) * 1000L
        if (fade <= 0 || duration < fade * 5 / 2) return
        val left = ((duration - active.currentPosition) / active.playbackParameters.speed).toLong()
        val key = active.currentMediaItemIndex to active.currentMediaItem?.mediaId
        if (left < fade + 6000 && preparedFor != key) {
            plan = match(active.currentMediaItem?.mediaId, active.getMediaItemAt(next).mediaId, 0.0)
            // On the beat, the song begins at its first one. That skips less than a beat.
            spare.setMediaItems(List(active.mediaItemCount) { active.getMediaItemAt(it) }, next, plan?.let { (it.first * 1000).toLong() } ?: 0)
            spare.playbackParameters = plan?.let { PlaybackParameters(parameters.speed * it.speed, parameters.pitch) } ?: parameters
            spare.repeatMode = active.repeatMode
            spare.volume = 0f
            spare.playWhenReady = false
            spare.prepare()
            preparedFor = key
        }
        if (left <= fade && preparedFor == key && spare.playbackState == Player.STATE_READY) {
            val wait = plan?.let { match(active.currentMediaItem?.mediaId, spare.currentMediaItem?.mediaId, active.currentPosition / 1000.0) }?.let { (it.untilBeat / parameters.speed * 1000).toLong() } ?: 0
            if (wait < 5) start(left) else {
                starting = true
                handler.postDelayed({ starting = false; if (active.isPlaying && preparedFor == key) start(left - wait) }, wait)
            }
        }
    }

    private fun start(ms: Long) {
        val old = active
        val new = spare
        new.repeatMode = old.repeatMode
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
        plan?.let { bending = true; handler.postDelayed({ align(old, new, it) }, 700) }
        ramp()
    }

    /** Two players never start in exactly no time. This hears how far the beats are apart, and lets the new song catch up over a second. */
    private fun align(old: ExoPlayer, new: ExoPlayer, plan: BeatMatch) {
        if (!fading || active !== new) return settle(new)
        val off = plan.beatsApart(old.currentPosition / 1000.0, new.currentPosition / 1000.0)
        val speed = parameters.speed * plan.speed
        // [off] beats in one second, on top of the speed it has.
        val catchUp = (off * plan.newBeatSeconds / speed).toFloat().coerceIn(-0.06f, 0.06f)
        new.playbackParameters = PlaybackParameters(speed * (1 + catchUp), parameters.pitch)
        handler.postDelayed({ if (active === new && bending) new.playbackParameters = PlaybackParameters(speed, parameters.pitch) }, 1000)
    }

    /** Back to the song's own tempo, slowly enough that nobody notices. */
    private fun settle(player: ExoPlayer) {
        val from = player.playbackParameters.speed
        fun step(i: Int) {
            if (active !== player || !bending) return
            player.playbackParameters = PlaybackParameters(from + (parameters.speed - from) * i / SETTLE_STEPS, parameters.pitch)
            if (i < SETTLE_STEPS) handler.postDelayed({ step(i + 1) }, 400) else bending = false
        }
        step(1)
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
        if (bending) settle(active)
        spare.pauseAtEndOfMediaItems = false
        dropSpare()
    }

    private fun dropPrepared() { if (preparedFor != null) dropSpare() }

    private fun dropSpare() {
        preparedFor = null
        plan = null
        spare.stop()
        spare.clearMediaItems()
    }

    fun release() {
        handler.removeCallbacksAndMessages(null)
        active.release()
        spare.release()
    }

    private companion object { const val SETTLE_STEPS = 10 }
}
