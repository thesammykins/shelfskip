package com.sammykins.player.core.downloads

import android.app.job.JobScheduler
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi

/** The networks a job may use. [override] is one download the viewer allowed to use metered data. */
internal data class JobPolicy(
    val unmetered: Boolean,
    val override: Boolean = false,
)

/** Android's hold on the transfers: a job for each download, and one for the batch. */
internal interface DownloadJobs {
    /** The jobs waiting or running, by ID. */
    suspend fun pending(): Map<Int, JobPolicy>

    /** Takes the place of any job with this ID. False when Android refuses. */
    suspend fun schedule(
        id: Int,
        size: Long,
        policy: JobPolicy,
    ): Boolean

    suspend fun cancel(id: Int)
}

internal fun downloadJobs(context: Context): DownloadJobs =
    if (Build.VERSION.SDK_INT >= 34) SystemJobs(context) else WorkerJobs(context)

/** Android 14's user-initiated jobs. They can only be scheduled while the app is visible. */
@RequiresApi(34)
internal class SystemJobs(
    private val context: Context,
) : DownloadJobs {
    private val scheduler = context.getSystemService(JobScheduler::class.java)

    override suspend fun pending() =
        scheduler.allPendingJobs.associate {
            it.id to JobPolicy(it.extras.getBoolean(UNMETERED), it.extras.getBoolean(METERED_OVERRIDE))
        }

    override suspend fun schedule(
        id: Int,
        size: Long,
        policy: JobPolicy,
    ): Boolean =
        try {
            scheduleDownload(context, id, size, policy.unmetered, policy.override) == JobScheduler.RESULT_SUCCESS
        } catch (_: IllegalStateException) {
            false // JobScheduler can reject a caller that exceeds its job limit.
        } catch (_: SecurityException) {
            false // The caller is no longer allowed to schedule a user-initiated job.
        }

    override suspend fun cancel(id: Int) = scheduler.cancel(id)
}
