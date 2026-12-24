package com.sammykins.player.core.downloads

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.Network
import android.os.Build
import android.os.PersistableBundle
import androidx.annotation.RequiresApi
import androidx.work.Configuration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Implement on the app or probe Application so a job can resume after process recreation. */
interface DownloadJobOwner : Configuration.Provider {
    val downloadEngine: DownloadEngine

    /** Android 10 to 13 only. Its job IDs keep clear of the app's own. */
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setJobSchedulerJobIdRange(1_000_000, Int.MAX_VALUE).build()

    /** A transfer using an unmetered job's assigned network, never the process's default route. */
    fun downloadSource(network: Network): OriginalSource? = null
}

/** The job that saves a batch. Single downloads use their row ID, which Room starts at 1. */
internal const val BATCH_JOB = -1
internal const val UNMETERED = "unmetered"
internal const val METERED_OVERRIDE = "metered_override"

/** Schedule from a visible app after enqueue. Returns JobScheduler's result; leave the row on failure. */
@RequiresApi(34)
fun scheduleDownload(
    context: Context,
    downloadId: Int,
    size: Long,
    unmetered: Boolean = false,
    meteredOverride: Boolean = false,
): Int {
    val scheduler = context.getSystemService(JobScheduler::class.java)
    val job =
        JobInfo
            .Builder(downloadId, ComponentName(context, DownloadJobService::class.java))
            .setUserInitiated(true)
            .setPersisted(true)
            .setRequiredNetworkType(if (unmetered) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
            .setExtras(
                PersistableBundle().apply {
                    putBoolean(UNMETERED, unmetered)
                    putBoolean(METERED_OVERRIDE, meteredOverride)
                },
            ).setEstimatedNetworkBytes(size, 0)
            .build()
    return scheduler.schedule(job)
}

/** Runs a job’s transfers. True when only the network stopped it, so it should run again. */
internal suspend fun DownloadEngine.run(
    jobId: Int,
    source: OriginalSource?,
): Boolean {
    val result = if (jobId == BATCH_JOB) drainBatch(source) else transfer(jobId, source)
    return result == DownloadState.Failed(DownloadFailure.Network)
}

internal fun Context.downloadNotification(): Notification {
    val channel = "original-downloads"
    getSystemService(NotificationManager::class.java).createNotificationChannel(
        NotificationChannel(channel, getString(R.string.download_job_channel), NotificationManager.IMPORTANCE_LOW),
    )
    return Notification
        .Builder(this, channel)
        .setSmallIcon(android.R.drawable.stat_sys_download)
        .setContentTitle(getString(R.string.download_job_title))
        .setProgress(0, 0, true)
        .build()
}

class DownloadJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val jobs = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        if (Build.VERSION.SDK_INT < 34) return false
        val owner = application as? DownloadJobOwner ?: return false
        setNotification(params, params.jobId, downloadNotification(), JOB_END_NOTIFICATION_POLICY_REMOVE)
        jobs[params.jobId] =
            scope.launch {
                var retry = false
                try {
                    val source =
                        if (params.extras.getBoolean(
                                UNMETERED,
                            )
                        ) {
                            params.network?.let(owner::downloadSource)
                        } else {
                            null
                        }
                    if (params.extras.getBoolean(UNMETERED) && source == null) {
                        retry = true
                        return@launch
                    }
                    retry = owner.downloadEngine.run(params.jobId, source)
                } finally {
                    // Once the system stops this run it owns rescheduling; do not finish it again.
                    if (jobs[params.jobId] == coroutineContext[Job]) {
                        jobs.remove(params.jobId)
                        jobFinished(params, retry)
                    }
                }
            }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        jobs.remove(params.jobId)?.cancel()
        return Build.VERSION.SDK_INT >= 34 &&
            params.stopReason != JobParameters.STOP_REASON_CANCELLED_BY_APP &&
            params.stopReason != JobParameters.STOP_REASON_USER
    }

    override fun onDestroy() {
        jobs.clear()
        scope.cancel()
        super.onDestroy()
    }
}
