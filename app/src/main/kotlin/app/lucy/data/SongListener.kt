package app.lucy.data

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import app.lucy.LucyApp
import app.lucy.audio.PcmReader
import app.lucy.core.Lyrics
import app.lucy.core.Mood
import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.core.dsp.VoiceCurve
import app.lucy.core.dsp.Windows
import app.lucy.core.isMissing
import app.lucy.core.moodAlbums
import app.lucy.core.soundOf
import app.lucy.core.themeOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.tensorflow.lite.Interpreter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

/** Google's YAMNet, which tells 521 kinds of sound apart. Takes [Windows.SIZE] samples at a time. */
class SoundModel(context: Context) : AutoCloseable {
    private val interpreter: Interpreter
    private val input = ByteBuffer.allocateDirect(Windows.SIZE * 4).order(ByteOrder.nativeOrder())
    private val output = arrayOf(FloatArray(CLASSES))

    init {
        val bytes = context.assets.open("listen.tflite").use { it.readBytes() }
        interpreter = Interpreter(ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).apply { rewind() }, Interpreter.Options().setNumThreads(2))
    }

    /** The result is only good until the next call. */
    fun hear(window: FloatArray): FloatArray {
        input.rewind(); input.asFloatBuffer().put(window)
        interpreter.run(input, output)
        return output[0]
    }

    override fun close() = interpreter.close()

    companion object { const val CLASSES = 521 }
}

/** What stays of a song after listening to it. */
class Heard(val voice: VoiceCurve, val sound: List<Int>)

data class MoodAlbum(val mood: Mood, val tracks: List<Track>, val cover: Track)

/** What [found] changes for a song whose lyrics have the times [marked]. A shift within what listening can tell, 0.3 seconds on songs with known times, is left alone. */
internal fun Track.withShift(found: Double?, marked: Int) = copy(shiftFor = marked, shiftHeard = found != null, lyricShift = found?.takeIf { abs(it) > 0.35 }?.toFloat() ?: 0f)

/** Milliseconds to add to the clock for lyrics, as worked out by listening. */
val Track.heardMs get() = (-lyricShift * 1000).roundToInt()

/** Tells these times from others. Raise the number when the matching changes, and a song is matched again, from what was heard, when it next plays. */
internal val Lyrics.marked get() = lines.map { it.time }.hashCode() * 31 + 2

/**
 * Listens to every song on the phone once. From the voice it learns where the words are sung, which lines the lyrics up
 * with this very recording, and from the sound and the words which albums by mood and genre the song belongs in.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SongListener(
    private val context: Context, private val library: Library, private val lyrics: LyricsRepo, private val settings: JsonStore<Settings>, importer: Importer, scope: CoroutineScope,
    private val hear: (Track, () -> Boolean) -> Heard? = Ears(context, library)::listen,
) {
    private val folder = File(context.filesDir, "voice").apply { mkdirs() }
    private val thread = Executors.newSingleThreadExecutor { Thread(it, "listener").apply { isDaemon = true } }.asCoroutineDispatcher()
    private val nudged = Channel<Unit>(Channel.CONFLATED)
    /** The song that is playing. It can't wait for its turn. */
    @Volatile private var playing: String? = null
    /** Songs that could not be read. They get another chance at the next start. */
    private val failed = MutableStateFlow<Set<String>>(emptySet())
    private var broken = false

    /** Songs still to listen to. */
    val left: StateFlow<Int> = combine(library.store.state, settings.state, failed) { d, s, f -> if (s.listen) d.tracks.count { it.wantsListening && it.id !in f } else 0 }
        .flowOn(Dispatchers.Default).stateIn(scope, SharingStarted.Eagerly, 0)

    val albums: StateFlow<List<MoodAlbum>> = library.store.state.map { it.tracks }.distinctUntilChanged().map { tracks ->
        val used = HashSet<String>()
        moodAlbums(tracks).map { (m, l) ->
            // Albums that share songs should not all wear the same cover.
            val cover = l.firstOrNull { (it.coverFile != null || it.coverUrl != null) && it.id !in used } ?: l[0]
            used += cover.id
            MoodAlbum(m, l, cover)
        }
    }.flowOn(Dispatchers.Default).stateIn(scope, SharingStarted.Eagerly, emptyList())

    init {
        scope.launch(thread) {
            while (!broken) {
                val now = playing?.let(library::find)?.takeIf { settings.value.listen && it.isHere && it.id !in failed.value }
                playing = null
                if (now != null) { work(now, true); continue }
                val next = if (settings.value.listen && importer.progress.value?.running != true && mayWork()) library.store.value.tracks.firstOrNull { it.wantsListening && it.id !in failed.value } else null
                if (next == null) { withTimeoutOrNull(LOOK_MS) { nudged.receive() }; continue }
                val began = SystemClock.elapsedRealtime()
                work(next, false)
                // On battery the phone rests as long as it worked, so it neither gets warm nor slow.
                val rest = if (charging()) 100 else (SystemClock.elapsedRealtime() - began).coerceIn(100, 20_000)
                if (playing == null) withTimeoutOrNull(rest) { nudged.receive() }
            }
        }
        scope.launch { left.map { it > 0 }.distinctUntilChanged().collect(::schedule) }
    }

    /** Call when a song starts. */
    fun started(id: String) { playing = id; nudged.trySend(Unit) }

    private fun charging() = context.getSystemService(BatteryManager::class.java).isCharging
    fun mayWork() = charging() || context.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) >= 30 && !context.getSystemService(PowerManager::class.java).isPowerSaveMode

    private suspend fun work(track: Track, urgent: Boolean) {
        try {
            val words = if (track.hasLyrics) lyrics.find(track)?.takeIf { it.synced } else null
            val file = File(folder, "${track.id}.bin")
            // A playing song is looked at again in case its lyrics were replaced.
            val open = words != null && track.shiftFor != words.marked
            var voice = if (file.exists()) VoiceCurve.of(file.readBytes()) else null
            var sound = track.sound
            if (sound == null || voice == null && open) {
                if (!urgent) Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                val heard = try { hear(track) { playing.let { it == null || it == track.id } } } finally { Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT) } ?: return
                file.writeBytes(heard.voice.toBytes())
                voice = heard.voice; sound = heard.sound
            }
            val theme = if (words != null) themeOf(words.lines.map { it.text }) else track.theme
            val shift = if (open) voice!!.shiftOf(words.lines, sameLength = words.duration?.let { abs(it - track.duration) <= 2 } == true) else null
            library.change(track.id) { t -> t.copy(sound = sound, theme = theme).let { if (open) it.withShift(shift, words.marked) else it } }
            // Lyrics that are promised but not there would bring the song back for ever.
            if (track.hasLyrics && words == null) failed.value += track.id
        } catch (_: IOException) {
            failed.value += track.id
        } catch (_: RuntimeException) {
            failed.value += track.id
        } catch (_: LinkageError) {
            // This phone can't run the model. Everything else works without it.
            broken = true
        }
    }

    private fun schedule(work: Boolean) {
        val jobs = context.getSystemService(JobScheduler::class.java)
        // Nothing is sent or fetched. Wi-Fi only tells that the phone is at home and idle enough.
        for ((id, rule) in listOf<Pair<Int, JobInfo.Builder.() -> JobInfo.Builder>>(
            CHARGING to { setRequiresCharging(true) }, ON_WIFI to { setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).setRequiresBatteryNotLow(true) },
        )) {
            if (id in ListenJob.running) continue
            if (!work) jobs.cancel(id)
            else if (jobs.getPendingJob(id) == null) jobs.schedule(JobInfo.Builder(id, ComponentName(context, ListenJob::class.java)).rule().setBackoffCriteria(60_000, JobInfo.BACKOFF_POLICY_LINEAR).setPersisted(true).build())
        }
    }

    companion object {
        internal const val CHARGING = 4
        internal const val ON_WIFI = 5
        private const val LOOK_MS = 60_000L
    }
}

private val Track.isHere get() = kind != TrackKind.DEMO && uri != null && !isMissing
internal val Track.wantsListening get() = isHere && (sound == null || hasLyrics && (shiftFor == null || theme == null))

/** Runs songs through the model. */
private class Ears(private val context: Context, private val library: Library) {
    /** Loading the model takes a moment and holds some memory, so it stays as long as songs keep coming. */
    private var model: SoundModel? = null
    private var used = 0

    /** Null when [goOn] said to stop. */
    fun listen(track: Track, goOn: () -> Boolean): Heard? {
        val uri = library.source(track, false) ?: throw IOException("No file")
        val m = model ?: SoundModel(context).also { model = it }
        val sing = ByteArrayOutputStream(); val speak = ByteArrayOutputStream()
        val sum = DoubleArray(SoundModel.CLASSES)
        var windows: Windows? = null
        var stopped = false
        PcmReader.decode(context, uri, track.codec) { data, frames, channels, rate ->
            (windows ?: Windows(rate, channels) { w ->
                val p = m.hear(w)
                sing.write(VoiceCurve.pack(p[SINGING]).toInt()); speak.write(VoiceCurve.pack(p[SPEECH]).toInt())
                for (i in sum.indices) sum[i] += p[i]
            }.also { windows = it }).add(data, frames)
            stopped = !goOn()
            !stopped && sing.size() < LONGEST
        }
        if (++used >= 50) { m.close(); model = null; used = 0 }
        if (stopped) return null
        val n = sing.size()
        if (n == 0) throw IOException("Too short")
        return Heard(VoiceCurve.of(sing.toByteArray() + speak.toByteArray()), soundOf(FloatArray(sum.size) { (sum[it] / n).toFloat() }))
    }

    private companion object {
        const val SPEECH = 0
        const val SINGING = 24
        /** Twenty minutes. What is longer is a mix or a talk. */
        const val LONGEST = 3000
    }
}

/** Lets Lucy go on listening with the app closed: on Wi-Fi, or while the phone charges. Android ends it after some minutes and starts it again later. */
class ListenJob : JobService() {
    private val waiting = HashMap<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as LucyApp
        running += params.jobId
        waiting[params.jobId] = app.scope.launch(Dispatchers.IO) {
            delay(5_000)
            // On a low battery there is nothing to hold the phone awake for.
            while (app.listener.left.value > 0 && app.listener.mayWork()) delay(3_000)
            app.library.store.write()
            running -= params.jobId
            jobFinished(params, app.listener.left.value > 0)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        waiting.remove(params.jobId)?.cancel()
        running -= params.jobId
        val app = application as LucyApp
        app.scope.launch(Dispatchers.IO) { app.library.store.write() }
        return app.listener.left.value > 0
    }

    companion object {
        @Volatile var running = emptySet<Int>()
            private set
    }
}
