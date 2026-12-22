package com.sammykins.player.playback

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import okhttp3.Call
import java.lang.ref.WeakReference

private class Sample(
    val server: WeakReference<Call.Factory>,
    val network: Network,
    val at: Long,
    val kbps: Long,
)

@Volatile private var latest: Sample? = null

internal fun Context.recentThroughput(calls: Call.Factory?): Long? {
    val sample = latest ?: return null
    if (calls == null || sample.server.get() !== calls ||
        SystemClock.elapsedRealtime() - sample.at > 120_000
    ) {
        return null
    }
    return sample.kbps.takeIf { getSystemService(ConnectivityManager::class.java).activeNetwork == sample.network }
}

/** Keep the initial fill estimate separate from bytes delivered during a real rebuffer. */
@OptIn(UnstableApi::class)
internal class StreamThroughput(
    context: Context,
    private val stream: Original.Stream,
) : TransferListener {
    @Volatile var stall: Rebuffer? = null
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    val windows = StallWindows()
    private var stallNetwork: Network? = null
    private var network: Network? = null
    private var start = 0L
    private var bytes = 0L
    private var done = false

    // Media3 delivers completed media loads on the player thread, separately from the loader callbacks below.
    val segments = SegmentRates()
    private var segmentNetwork: Network? = null

    fun beginStall() {
        val route = connectivity.activeNetwork
        if (route != stallNetwork) windows.clear()
        stallNetwork = route
        stall = Rebuffer(SystemClock.elapsedRealtime())
    }

    fun sample(active: Rebuffer): Rebuffer.Measurement? {
        if (stallNetwork == null || stallNetwork != connectivity.activeNetwork) {
            windows.clear()
            return null
        }
        return windows.sample(active, SystemClock.elapsedRealtime())
    }

    fun completedSegment(
        bytes: Long,
        elapsedMs: Long,
    ) {
        if (!stream.converted) return
        val route = connectivity.activeNetwork
        if (route != segmentNetwork) segments.clear()
        segmentNetwork = route
        if (route != null) segments.record(SystemClock.elapsedRealtime(), bytes, elapsedMs)
    }

    fun fitsOriginal(kbps: Int) =
        segmentNetwork != null && segmentNetwork == connectivity.activeNetwork &&
            segments.fits(kbps, SystemClock.elapsedRealtime())

    override fun onTransferStart(
        source: DataSource,
        dataSpec: DataSpec,
        isNetwork: Boolean,
    ) {
        if (done || !isNetwork || dataSpec.uri.toString() != stream.url.toString()) return
        network = connectivity.activeNetwork
        start = SystemClock.elapsedRealtime()
        bytes = 0
    }

    override fun onBytesTransferred(
        source: DataSource,
        dataSpec: DataSpec,
        isNetwork: Boolean,
        bytesTransferred: Int,
    ) {
        val active = stall
        if ((active == null && network == null) || !isNetwork ||
            dataSpec.uri.toString() != stream.url.toString()
        ) {
            return
        }
        active?.read(bytesTransferred)
        val route = network ?: return
        bytes += bytesTransferred
        if (bytes < 4 * 1024 * 1024) return
        val now = SystemClock.elapsedRealtime()
        val elapsed = now - start
        if (elapsed in 1..30_000 && route == connectivity.activeNetwork) {
            latest = Sample(WeakReference(stream.calls), route, now, bytes * 8 / elapsed)
        }
        done = true
        network = null
    }

    override fun onTransferEnd(
        source: DataSource,
        dataSpec: DataSpec,
        isNetwork: Boolean,
    ) {
        if (dataSpec.uri.toString() == stream.url.toString()) network = null
    }

    override fun onTransferInitializing(
        source: DataSource,
        dataSpec: DataSpec,
        isNetwork: Boolean,
    ) = Unit
}
