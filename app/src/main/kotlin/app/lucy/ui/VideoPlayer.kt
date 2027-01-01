package app.lucy.ui

import android.annotation.SuppressLint
import android.app.Application
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import app.lucy.core.VideoCandidate
import kotlinx.coroutines.flow.MutableStateFlow

enum class VideoStatus { IDLE, FINDING, BUFFERING, PLAYING, PAUSED, ENDED, FAILED }

data class VideoState(
    val status: VideoStatus = VideoStatus.IDLE,
    val candidates: List<VideoCandidate> = emptyList(),
    val index: Int = 0,
    val duration: Double = 0.0,
    val error: String? = null,
)

/**
 * The official YouTube IFrame Player in a WebView. It is always visible while it plays, and it pauses
 * when Lucy leaves the screen, as YouTube's terms ask. Its sound does not pass through Lucy's EQ.
 */
class VideoPlayer(private val app: Application, private val onChange: (VideoState) -> Unit) {
    val state = MutableStateFlow(VideoState())
    private val main = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    /** Goes up when Android kills the web page, so the screen asks for a new view. */
    val generation = MutableStateFlow(0)
    /** YouTube's own full-screen picture while it is open. */
    val full = MutableStateFlow<View?>(null)
    private var endFull: WebChromeClient.CustomViewCallback? = null
    private var ready = false
    /** YouTube's script did not load, so this page will never get ready. */
    private var broken = false
    private var clockAt = 0L
    private var clock = 0.0

    private fun set(s: VideoState) { state.value = s; onChange(s) }

    fun finding() {
        if (broken) { broken = false; web?.let(::page) }
        evaluate("lucyStop()"); clock = 0.0; set(VideoState(VideoStatus.FINDING))
    }
    fun failed(message: String) = set(state.value.copy(status = VideoStatus.FAILED, error = message))

    fun load(candidates: List<VideoCandidate>, index: Int = 0) {
        if (candidates.isEmpty()) return failed("No video found for this song")
        clock = 0.0
        set(VideoState(VideoStatus.BUFFERING, candidates, index, candidates[index].duration.toDouble()))
        if (ready) open() else if (broken) failed("YouTube could not be reached")
    }

    fun choose(index: Int) = load(state.value.candidates, index)

    private fun open() { state.value.candidates.getOrNull(state.value.index)?.let { evaluate("lucyLoad('${it.videoId}')") } }
    fun play() = evaluate("p.playVideo()")
    fun pause() = evaluate("p.pauseVideo()")
    fun stop() { leaveFull(); evaluate("lucyStop()"); state.value = VideoState() }

    fun leaveFull() {
        full.value = null
        // Cleared first, because the page answers by closing once more.
        endFull.also { endFull = null }?.onCustomViewHidden()
    }
    fun seek(seconds: Double) { clock = seconds; clockAt = SystemClock.elapsedRealtime(); evaluate("p.seekTo($seconds,true)") }

    /** YouTube reports its time in steps; between reports the clock runs on by itself. */
    fun position(): Double =
        if (state.value.status == VideoStatus.PLAYING) clock + ((SystemClock.elapsedRealtime() - clockAt) / 1000.0).coerceIn(0.0, 1.0) else clock

    private fun evaluate(js: String) { if (ready) web?.evaluateJavascript(js, null) }

    @SuppressLint("SetJavaScriptEnabled")
    fun view(): WebView {
        web?.let { (it.parent as? ViewGroup)?.removeView(it); return it }
        val w = WebView(app)
        w.setBackgroundColor(Color.BLACK)
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.settings.mediaPlaybackRequiresUserGesture = false
        w.addJavascriptInterface(Bridge(), "Lucy")
        w.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (full.value != null) return callback.onCustomViewHidden()
                endFull = callback
                full.value = view
            }
            override fun onHideCustomView() = leaveFull()
        }
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                // Taps on the title or logo belong in YouTube itself.
                if (request.hasGesture() && request.url.scheme == "https")
                    runCatching { app.startActivity(Intent(Intent.ACTION_VIEW, request.url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                return true
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                (view.parent as? ViewGroup)?.removeView(view)
                view.destroy()
                web = null
                ready = false
                leaveFull()
                generation.value++
                failed("The video player stopped. Try again.")
                return true
            }
        }
        // YouTube requires a Referer that names the app (error 153 without one); the base address provides it.
        page(w)
        web = w
        return w
    }

    private fun page(w: WebView) = w.loadDataWithBaseURL(ORIGIN, PAGE, "text/html", "utf-8", null)

    fun release() { leaveFull(); web?.destroy(); web = null; ready = false }

    /** Reports only. The page cannot make Lucy do anything through this. */
    inner class Bridge {
        @JavascriptInterface fun ready() = post { ready = true; if (state.value.status == VideoStatus.BUFFERING) open() }
        @JavascriptInterface fun offline() = post { broken = true; failed("YouTube could not be reached") }

        @JavascriptInterface fun time(t: Double, d: Double) = post {
            if (!t.isFinite()) return@post
            clock = t
            clockAt = SystemClock.elapsedRealtime()
            if (d.isFinite() && d > 0 && d != state.value.duration) set(state.value.copy(duration = d))
        }

        @JavascriptInterface fun state(code: Int) = post {
            if (state.value.status == VideoStatus.IDLE || state.value.status == VideoStatus.FINDING) return@post
            val status = when (code) { 0 -> VideoStatus.ENDED; 1 -> VideoStatus.PLAYING; 2 -> VideoStatus.PAUSED; 3 -> VideoStatus.BUFFERING; else -> return@post }
            clockAt = SystemClock.elapsedRealtime()
            set(state.value.copy(status = status, error = null))
        }

        @JavascriptInterface fun error(code: Int) = post {
            val s = state.value
            // 101 and 150: the owner does not allow embedding. 100: gone. 2 and 5: unplayable. Try the next upload.
            if (s.index + 1 < s.candidates.size) load(s.candidates, s.index + 1)
            else failed(if (code == 101 || code == 150) "None of these uploads may be played outside YouTube" else "YouTube could not play this song (error $code)")
        }

        private fun post(action: () -> Unit) { main.post(action) }
    }

    private companion object {
        const val ORIGIN = "https://app.lucy"
        val PAGE = """
<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1"><meta name="referrer" content="strict-origin-when-cross-origin">
<style>html,body,#p{margin:0;width:100%;height:100%;background:#000;overflow:hidden}</style></head><body><div id="p"></div><script>
var p, fresh=false;
function onYouTubeIframeAPIReady(){
  p=new YT.Player('p',{width:'100%',height:'100%',playerVars:{playsinline:1,rel:0,start:0,origin:'$ORIGIN',widget_referrer:'$ORIGIN'},events:{
    onReady:function(){Lucy.ready();setInterval(function(){try{if(p.getPlayerState()==1)Lucy.time(p.getCurrentTime(),p.getDuration())}catch(e){}},100)},
    onStateChange:function(e){
      // A remembered position must never win over 0:00.
      if(e.data==1&&fresh){fresh=false;if(p.getCurrentTime()>1.5)p.seekTo(0,true)}
      Lucy.state(e.data)},
    onError:function(e){Lucy.error(e.data)}}});
}
function lucyLoad(id){fresh=true;p.loadVideoById({videoId:id,startSeconds:0})}
function lucyStop(){if(p&&p.stopVideo)p.stopVideo()}
</script><script src="https://www.youtube.com/iframe_api" onerror="Lucy.offline()"></script></body></html>""".trimIndent()
    }
}
