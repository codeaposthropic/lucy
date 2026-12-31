@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.lucy.audio

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.lucy.LucyApp
import app.lucy.MainActivity
import app.lucy.R
import app.lucy.core.Track
import app.lucy.ui.Artwork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Cover, song and three buttons on the home screen. */
class LucyWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val app = context.applicationContext as LucyApp
        val wait = goAsync()
        app.scope.launch { try { app.widget.draw() } finally { wait.finish() } }
    }

    companion object {
        const val PLAY = "app.lucy.widget.PLAY"
        const val NEXT = "app.lucy.widget.NEXT"
        const val BACK = "app.lucy.widget.BACK"
    }
}

/** Knows what is playing, and repaints the widget when that changes. */
class WidgetPainter(private val app: LucyApp) {
    private data class Shown(val id: String?, val title: String, val artist: String, val cover: Any?, val playing: Boolean)
    private var shown: Shown? = null
    /** One at a time, or an older song could be painted last. */
    private val turn = Mutex()
    private var picture: Pair<Any?, Bitmap?>? = null
    @Volatile private var track: Track? = null
    @Volatile private var playing = false

    private val ids get() = AppWidgetManager.getInstance(app).getAppWidgetIds(ComponentName(app, LucyWidget::class.java))

    fun show(track: Track?, playing: Boolean) {
        if (track != null) this.track = track
        this.playing = playing
        app.scope.launch { if (ids.isNotEmpty()) draw(onlyChanges = true) }
    }

    suspend fun draw(onlyChanges: Boolean = false) = turn.withLock { paint(onlyChanges) }

    private suspend fun paint(onlyChanges: Boolean) {
        val t = track ?: app.queue.value.let { q -> q.mediaIds.getOrNull(q.index) }?.removePrefix(AudioBus.CLIP)?.let(app.library::find)
        val next = Shown(t?.id, t?.title ?: "Lucy", t?.artist ?: "Tap to pick a song", t?.let(app.library::artwork), playing)
        if (onlyChanges && next == shown) return
        shown = next
        // Widgets are sent from one process to another, which only works for small pictures.
        val art = picture?.takeIf { it.first == next.cover }?.second ?: withContext(Dispatchers.IO) { t?.let { runCatching { Artwork.bitmap(app, app.library, it, 240) }.getOrNull() } }.also { picture = next.cover to it }
        val v = RemoteViews(app.packageName, R.layout.widget)
        v.setTextViewText(R.id.title, next.title)
        v.setTextViewText(R.id.artist, next.artist)
        if (art != null) v.setImageViewBitmap(R.id.cover, art) else v.setImageViewResource(R.id.cover, R.drawable.widget_cover)
        v.setImageViewResource(R.id.play, if (next.playing) R.drawable.ic_pause else R.drawable.ic_play)
        v.setContentDescription(R.id.play, if (next.playing) "Pause" else "Play")
        fun press(action: String) = PendingIntent.getBroadcast(app, 0, Intent(app, WidgetButtons::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        v.setOnClickPendingIntent(R.id.play, press(LucyWidget.PLAY))
        v.setOnClickPendingIntent(R.id.next, press(LucyWidget.NEXT))
        v.setOnClickPendingIntent(R.id.back, press(LucyWidget.BACK))
        v.setOnClickPendingIntent(R.id.widget, PendingIntent.getActivity(app, 1, Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        AppWidgetManager.getInstance(app).updateAppWidget(ids, v)
    }
}

/** Does what the widget's buttons say, also when Lucy isn't running. Then the last queue is picked up. */
class WidgetButtons : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as LucyApp
        val action = intent.action
        val wait = goAsync()
        val future = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
        future.addListener({
            val c = runCatching { future.get() }.getOrNull() ?: return@addListener wait.finish()
            val fresh = c.mediaItemCount == 0
            if (fresh) {
                val q = app.queue.value
                val ids = q.mediaIds.filter { app.library.find(it.removePrefix(AudioBus.CLIP)) != null }
                val at = ids.indexOf(q.mediaIds.getOrNull(q.index)).coerceAtLeast(0)
                if (ids.isEmpty()) app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) else c.setMediaItems(ids.map { MediaItem.Builder().setMediaId(it).build() }, at, 0)
            }
            when (action) {
                LucyWidget.PLAY -> if (c.playWhenReady && c.playbackState != Player.STATE_IDLE && c.playbackState != Player.STATE_ENDED) c.pause() else { if (c.playbackState == Player.STATE_ENDED) c.seekTo(0, 0); c.prepare(); c.play() }
                LucyWidget.NEXT -> { c.seekToNextMediaItem(); c.prepare(); c.play() }
                LucyWidget.BACK -> { if (c.currentPosition > 3000) c.seekTo(0) else c.seekToPreviousMediaItem(); c.prepare(); c.play() }
            }
            // Let go only when the service stands on its own.
            app.scope.launch(Dispatchers.Main) { delay(2500); c.release(); wait.finish() }
        }, ContextCompat.getMainExecutor(app))
    }
}
