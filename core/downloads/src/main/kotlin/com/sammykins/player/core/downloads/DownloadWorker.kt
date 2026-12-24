package com.sammykins.player.core.downloads

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import kotlinx.coroutines.flow.first

private const val DOWNLOAD = "download"
private const val JOB = "job:"

/** Android 10 to 13 have no user-initiated job, so WorkManager runs these in a foreground service. */
internal class WorkerJobs(
    private val context: Context,
) : DownloadJobs {
    // Opening it starts WorkManager, so wait until there is a transfer to ask about.
    private val work by lazy { WorkManager.getInstance(context) }

    override suspend fun pending() =
        work
            .getWorkInfosByTagFlow(DOWNLOAD)
            .first()
            .filterNot { it.state.isFinished }
            .associate { info ->
                val id =
                    info.tags
                        .first { it.startsWith(JOB) }
                        .removePrefix(JOB)
                        .toInt()
                id to JobPolicy(UNMETERED in info.tags, METERED_OVERRIDE in info.tags)
            }

    override suspend fun schedule(
        id: Int,
        size: Long,
        policy: JobPolicy,
    ): Boolean {
        val network = if (policy.unmetered) NetworkType.UNMETERED else NetworkType.CONNECTED
        val request =
            OneTimeWorkRequestBuilder<DownloadWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
                .setInputData(workDataOf(JOB to id, UNMETERED to policy.unmetered))
                .addTag(DOWNLOAD)
                .addTag("$JOB$id")
                .apply {
                    if (policy.unmetered) addTag(UNMETERED)
                    if (policy.override) addTag(METERED_OVERRIDE)
                }.build()
        work.enqueueUniqueWork("$JOB$id", ExistingWorkPolicy.REPLACE, request).await()
        return true
    }

    override suspend fun cancel(id: Int) {
        work.cancelUniqueWork("$JOB$id").await()
    }
}

internal class DownloadWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    private val job = inputData.getInt(JOB, 0)

    override suspend fun getForegroundInfo() = ForegroundInfo(job, applicationContext.downloadNotification())

    override suspend fun doWork(): Result {
        val owner = applicationContext as? DownloadJobOwner ?: return Result.failure()
        try {
            setForeground(getForegroundInfo())
        } catch (_: IllegalStateException) {
            // Android 12 and 13 refuse this when a waiting download carries on out of sight. It still runs, ten
            // minutes at a time.
        }
        val source =
            if (inputData.getBoolean(UNMETERED, false)) {
                (network ?: applicationContext.unmeteredNetwork())?.let(owner::downloadSource) ?: return Result.retry()
            } else {
                null
            }
        return if (owner.downloadEngine.run(job, source)) Result.retry() else Result.success()
    }
}

/** WorkManager names the network it found only when JobScheduler started the work. */
private fun Context.unmeteredNetwork(): Network? {
    val connectivity = getSystemService(ConnectivityManager::class.java)
    return connectivity.activeNetwork?.takeIf {
        connectivity.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    }
}
