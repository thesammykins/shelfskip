package com.sammykins.player

import android.annotation.SuppressLint
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.net.ConnectivityManager
import android.net.Network
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.sammykins.player.feature.onboarding.savedJellyfin
import com.sammykins.player.feature.player.bookmarkRetries
import com.sammykins.player.feature.player.syncBookmarks
import com.sammykins.player.playback.PlaybackProgress
import com.sammykins.player.plex.PlexSignInRequired
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

private const val BOOKMARK_JOB = -2
private val needsRetry = MutableStateFlow(false)

/** A server can restart without a network change, and Android can defer even a ready job. */
internal fun LifecycleOwner.retryBookmarksWhileVisible() {
    lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.STARTED) {
            needsRetry.collectLatest { pending ->
                if (!pending) return@collectLatest
                while (true) {
                    delay(15_000)
                    bookmarkRetries.tryEmit(Unit)
                }
            }
        }
    }
}

/** Try the server directly while running, including on a LAN that Android hasn't validated. */
internal fun PlayerApplication.watchBookmarks() {
    val scheduler = getSystemService(JobScheduler::class.java)
    val connectivity = getSystemService(ConnectivityManager::class.java)
    connectivity.registerDefaultNetworkCallback(
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                bookmarkRetries.tryEmit(Unit)
            }
        },
    )
    CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
        bookmarkRetries.onSubscription { emit(Unit) }.conflate().collect {
            if (PlaybackProgress.pendingServers(this@watchBookmarks).isEmpty()) {
                needsRetry.value = false
                return@collect
            }
            if (scheduler.getPendingJob(BOOKMARK_JOB) == null) {
                scheduler.schedule(
                    JobInfo
                        .Builder(BOOKMARK_JOB, ComponentName(this@watchBookmarks, BookmarkJob::class.java))
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .setMinimumLatency(30_000)
                        .setPersisted(true)
                        .build(),
                )
            }
            needsRetry.value = connectivity.activeNetwork != null && drainBookmarks()
        }
    }
}

private suspend fun PlayerApplication.drainBookmarks(): Boolean =
    withContext(Dispatchers.IO) {
        var retry = false
        for (id in PlaybackProgress.pendingServers(this@drainBookmarks)) {
            try {
                if (id.startsWith("jellyfin_")) {
                    val server = savedJellyfin(id) ?: continue
                    syncBookmarks(this@drainBookmarks, server)
                } else {
                    val server = session.server(id)
                    if (server.storageId != id) continue
                    syncBookmarks(this@drainBookmarks, server)
                }
                if (PlaybackProgress(this@drainBookmarks, id).unsent().isNotEmpty()) retry = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: PlexSignInRequired) {
                // Selecting this viewer again drains their journal.
            } catch (_: Exception) {
                retry = true
            }
        }
        retry
    }

// DownloadJobOwner sets the range for the whole app.
@SuppressLint("SpecifyJobSchedulerIdRange")
class BookmarkJob : JobService() {
    private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        running =
            CoroutineScope(Dispatchers.Main).launch {
                val retry = (application as PlayerApplication).drainBookmarks()
                jobFinished(params, retry)
            }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        return true
    }
}
