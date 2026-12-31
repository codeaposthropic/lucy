package app.lucy.data

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.provider.MediaStore
import app.lucy.LucyApp
import app.lucy.core.SETTLE_MS
import app.lucy.core.Watch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.TimeUnit

/** Notices music that appears on the phone and hands it to the importer. Covers, names and lyrics then follow as for any other song. */
class NewSongs(private val context: Context, private val settings: JsonStore<Settings>, private val library: Library, private val importer: Importer, scope: CoroutineScope) {
    private val watch = JsonStore(File(context.filesDir, "watch.json"), Watch.serializer(), Watch(), scope)
    private val jobs = context.getSystemService(JobScheduler::class.java)
    private val wanted = Channel<Unit>(Channel.CONFLATED)
    private val turn = Mutex()

    init {
        // A null handler delivers on a binder thread, and all this does is ring the bell.
        context.contentResolver.registerContentObserver(MUSIC, true, object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) = look()
        })
        scope.launch {
            for (x in wanted) {
                // One copied album sends many signals.
                delay(BURST_MS)
                wanted.tryReceive()
                lookNow()
            }
        }
        scope.launch { settings.state.map { it.autoAdd }.distinctUntilChanged().collect { on -> if (on) { schedule(); look() } else { jobs.cancel(ON_CHANGE); jobs.cancel(NOW_AND_THEN) } } }
    }

    /** Has a look soon. Cheap to call often. */
    fun look() { wanted.trySend(Unit) }

    /** Looks, and stays until files that are still being copied are done, within reason. */
    suspend fun lookNow(): Unit = turn.withLock {
        for (i in 1..TRIES) {
            if (!settings.value.autoAdd) break
            val (next, unfinished) = importer.addNew(watch.value)
            watch.update { next }
            if (!unfinished) break
            delay(SETTLE_MS)
        }
    }

    /** For when the process may end right after. */
    fun save() { watch.write(); library.store.write() }

    /** Android starts Lucy when music is added. It forgets that at a restart of the phone, so a second job drops by now and then and sets it up again. */
    fun schedule(again: Boolean = false) {
        if (!settings.value.autoAdd) return
        val service = ComponentName(context, NewSongsJob::class.java)
        if (again || jobs.getPendingJob(ON_CHANGE) == null) jobs.schedule(
            JobInfo.Builder(ON_CHANGE, service)
                .addTriggerContentUri(JobInfo.TriggerContentUri(MUSIC, JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS))
                .setTriggerContentUpdateDelay(SETTLE_MS)
                .setTriggerContentMaxDelay(TimeUnit.MINUTES.toMillis(2))
                .build(),
        )
        if (jobs.getPendingJob(NOW_AND_THEN) == null) jobs.schedule(
            JobInfo.Builder(NOW_AND_THEN, service).setPeriodic(TimeUnit.HOURS.toMillis(6)).setPersisted(true).build(),
        )
    }

    companion object {
        private val MUSIC: Uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        const val ON_CHANGE = 2
        const val NOW_AND_THEN = 3
        private const val BURST_MS = 2_000L
        private const val TRIES = 30
    }
}

class NewSongsJob : JobService() {
    private val looking = HashMap<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as LucyApp
        looking[params.jobId] = app.scope.launch(Dispatchers.IO) {
            app.newSongs.lookNow()
            app.newSongs.save()
            jobFinished(params, false)
            // The job for changes runs only once, and setting a new one any earlier would have cut this one off.
            app.newSongs.schedule(again = params.jobId == NewSongs.ON_CHANGE)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        looking.remove(params.jobId)?.cancel()
        val app = application as LucyApp
        app.scope.launch(Dispatchers.IO) { app.newSongs.save() }
        return true
    }
}
