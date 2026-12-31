package app.lucy.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import app.lucy.LucyApp
import app.lucy.MainActivity
import app.lucy.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/** Android starts this now and then on Wi-Fi, also while Lucy is closed, to see whether the PC has something. */
class PcJob : JobService() {
    private val running = HashMap<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as LucyApp
        running[params.jobId] = app.scope.launch(Dispatchers.IO) {
            val done = app.pc.go() != null
            // The regular job comes back by itself. The other one was in the middle of something.
            jobFinished(params, params.jobId == NOW && !done)
        }
        return true
    }

    /** Android takes the time back after some minutes. Asking for more brings the rest soon. */
    override fun onStopJob(params: JobParameters): Boolean {
        val busy = (application as LucyApp).pc.status.value.phase == PcPhase.RECEIVING
        running.remove(params.jobId)?.cancel()
        if (params.jobId == REGULAR && busy) now(this)
        return params.jobId == NOW
    }

    companion object {
        private const val REGULAR = 4
        private const val NOW = 5
        private fun jobs(context: Context) = context.getSystemService(JobScheduler::class.java)
        private fun job(context: Context, id: Int) = JobInfo.Builder(id, ComponentName(context, PcJob::class.java)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).setPersisted(true)

        fun schedule(context: Context, on: Boolean) {
            if (!on) { jobs(context).cancel(REGULAR); jobs(context).cancel(NOW) }
            else if (jobs(context).getPendingJob(REGULAR) == null) jobs(context).schedule(job(context, REGULAR).setPeriodic(TimeUnit.MINUTES.toMillis(15)).build())
        }

        fun now(context: Context) { jobs(context).schedule(job(context, NOW).setBackoffCriteria(30_000, JobInfo.BACKOFF_POLICY_LINEAR).build()) }
    }
}

/** Keeps the line to the PC open for those who want their songs within seconds. Android shows a notification for it. */
class PcService : Service() {
    private var holding = false
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as LucyApp
        val state = app.pc.store.value
        try {
            val note = notification(state.pc?.name ?: "your PC")
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTE, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) else startForeground(NOTE, note)
        } catch (e: Exception) {
            Log.w("Lucy", "Android would not keep the line open", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!state.always || state.pc == null) { stopSelf(); return START_NOT_STICKY }
        if (!holding) { holding = true; app.pc.hold() }
        return START_STICKY
    }

    override fun onDestroy() {
        if (holding) (application as LucyApp).pc.release()
        super.onDestroy()
    }

    private fun notification(pc: String): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Line to your PC", NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) })
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notification).setContentTitle("Ready for songs from $pc").setContentIntent(open).setOngoing(true).build()
    }

    companion object {
        private const val NOTE = 7001
        private const val CHANNEL = "pc"
        fun follow(context: Context, on: Boolean) {
            val intent = Intent(context, PcService::class.java)
            if (on) runCatching { context.startForegroundService(intent) }.onFailure { Log.w("Lucy", "Android would not start the line to the PC", it) } else context.stopService(intent)
        }
    }
}

/** After a restart of the phone or an update of Lucy, the open line comes back. */
class PcWake : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val state = (context.applicationContext as LucyApp).pc.store.value
        if (state.always && state.pc != null) PcService.follow(context, true)
    }
}
