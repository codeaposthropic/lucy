package app.lucy.data

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import app.lucy.LucyApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.launch

/**
 * Keeps covers, names and lyrics coming while Lucy is closed. The finders work whenever the process lives, so all
 * that is needed is a job that has Android start it, on the kind of connection the user allows.
 */
class BackgroundWork(private val context: Context, library: Library, settings: JsonStore<Settings>, covers: CoverFinder, scope: CoroutineScope) {
    private data class Need(val work: Boolean, val mobile: Boolean)

    private val need = combine(library.store.state, settings.state, covers.status) { data, s, c ->
        // Someone who stopped the search does not want it back behind their back.
        val look = s.autoCovers && c.phase != CoverPhase.PAUSED && data.tracks.any { it.wantsLook }
        Need(look || s.autoLyrics && data.tracks.any { it.wantsLyrics }, s.coversOnMobile)
    }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, null)

    /** Songs are left, including those that failed and wait for another try. */
    val unfinished get() = need.value?.work ?: true

    init {
        scope.launch { need.collect { if (it != null) schedule(it) } }
    }

    private fun schedule(need: Need) {
        val jobs = context.getSystemService(JobScheduler::class.java)
        val type = if (need.mobile) JobInfo.NETWORK_TYPE_ANY else JobInfo.NETWORK_TYPE_UNMETERED
        // A running job ends by itself. Cancelling or replacing it here would cut off its last save.
        if (!need.work) { if (!FinderJob.running) jobs.cancel(ID); return }
        @Suppress("DEPRECATION") // The replacement needs API 28 and says the same.
        if (jobs.getPendingJob(ID)?.let { it.networkType == type && it.backoffPolicy == JobInfo.BACKOFF_POLICY_LINEAR } == true || FinderJob.running && jobs.getPendingJob(ID)?.networkType == type) return
        jobs.schedule(
            JobInfo.Builder(ID, ComponentName(context, FinderJob::class.java))
                .setRequiredNetworkType(type)
                .setBackoffCriteria(BACKOFF_MS, JobInfo.BACKOFF_POLICY_LINEAR)
                .setPersisted(true)
                .build(),
        )
    }

    private companion object {
        const val ID = 1
        const val BACKOFF_MS = 60_000L
    }
}

/** Holds the process awake until the finders have nothing left to ask. Android ends it after some minutes and starts it again later. */
class FinderJob : JobService() {
    private var waiting: Job? = null

    @OptIn(FlowPreview::class)
    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as LucyApp
        running = true
        app.covers.retry()
        app.lyricsFinder.retry()
        waiting = app.scope.launch(Dispatchers.IO) {
            // The quiet spell covers the first moments, before the connection is known, and the handover from covers to lyrics.
            combine(app.covers.status, app.lyricsFinder.status) { c, l -> c.phase == CoverPhase.LOOKING || l.phase == LyricsPhase.LOOKING || l.phase == LyricsPhase.AFTER_COVERS }
                .distinctUntilChanged().debounce(QUIET_MS).first { !it }
            app.library.store.write()
            running = false
            jobFinished(params, app.background.unfinished)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        waiting?.cancel()
        running = false
        val app = application as LucyApp
        app.scope.launch(Dispatchers.IO) { app.library.store.write() }
        return app.background.unfinished
    }

    companion object {
        private const val QUIET_MS = 10_000L
        @Volatile var running = false
            private set
    }
}
