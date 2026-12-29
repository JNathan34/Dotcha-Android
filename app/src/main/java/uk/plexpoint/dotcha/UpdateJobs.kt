package uk.plexpoint.dotcha

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

internal const val UPDATE_INTERVAL = 6L * 60 * 60 * 1000
internal const val UPDATE_JOB = 5201
internal const val UPDATE_NOTICE = 5202
internal const val IDLE_UPDATE_JOB = 5203
internal const val OPEN_UPDATES = "uk.plexpoint.dotcha.OPEN_UPDATES"

internal fun Context.unmeteredInternet(): Boolean = runCatching {
    val network = getSystemService(ConnectivityManager::class.java)
    val capabilities = network.getNetworkCapabilities(network.activeNetwork) ?: return false
    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
}.getOrDefault(false)

/** Persist only the schedule. No credentials, release links or app state in the job arguments. */
internal fun Context.scheduleUpdates(enabled: Boolean): Boolean = runCatching {
    val scheduler = getSystemService(JobScheduler::class.java)
    if (!enabled) {
        scheduler.cancel(UPDATE_JOB)
        scheduler.cancel(IDLE_UPDATE_JOB)
        true
    } else if (scheduler.getPendingJob(UPDATE_JOB) != null) true
    else {
        val job = JobInfo.Builder(UPDATE_JOB, ComponentName(this, ReleaseJob::class.java))
            .setPeriodic(UPDATE_INTERVAL)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
            .setRequiresStorageNotLow(true)
            .setPersisted(true).build()
        scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS
    }
}.getOrDefault(false)

/** Give an already-downloaded update one chance when the user puts the phone down. */
internal fun Context.idleUpdate() {
    runCatching {
        val scheduler = getSystemService(JobScheduler::class.java)
        if (scheduler.getPendingJob(IDLE_UPDATE_JOB) == null) {
            scheduler.schedule(JobInfo.Builder(IDLE_UPDATE_JOB, ComponentName(this, ReleaseJob::class.java))
                .setRequiresDeviceIdle(true)
                .setRequiresStorageNotLow(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setMinimumLatency(120_000L)
                .build())
        }
    }
}

class ReleaseJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var work: Job? = null
    private var waiting: Job? = null
    private var jobId = -1
    override fun onStartJob(params: JobParameters): Boolean {
        if (params.jobId !in setOf(UPDATE_JOB, IDLE_UPDATE_JOB) || work != null) return false
        val check = (application as DotchaApp).updates.automaticCheck(idle = params.jobId == IDLE_UPDATE_JOB) ?: return false
        jobId = params.jobId
        work = check
        waiting = scope.launch {
            check.join()
            work = null
            jobId = -1
            jobFinished(params, false)
        }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean {
        if (jobId != params.jobId) return false
        waiting?.cancel()
        work?.cancel()
        work = null
        jobId = -1
        return false
    }
    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

internal fun Context.updateNotice(message: String?) {
    runCatching {
        val manager = getSystemService(NotificationManager::class.java)
        if (message == null) {
            manager.cancel(UPDATE_NOTICE)
            return
        }
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED ||
            !manager.areNotificationsEnabled()) return
        val channel = "dotcha.updates"
        manager.createNotificationChannel(NotificationChannel(channel, tr("App updates"),
            NotificationManager.IMPORTANCE_LOW))
        val open = Intent(this, MainActivity::class.java).setAction(OPEN_UPDATES)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val intent = PendingIntent.getActivity(this, UPDATE_NOTICE, open,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        manager.notify(UPDATE_NOTICE, Notification.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_glasses)
            .setContentTitle("Dotcha").setContentText(message)
            .setStyle(Notification.BigTextStyle().bigText(message))
            .setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true).setContentIntent(intent).build())
    }
}
