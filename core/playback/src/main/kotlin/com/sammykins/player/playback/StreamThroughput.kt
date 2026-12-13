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

/** Measure the initial buffer fill only. Later reads can be paced by playback or a pause. */
@OptIn(UnstableApi::class)
internal class StreamThroughput(
    context: Context,
    private val stream: Original.Stream,
) : TransferListener {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private var network: Network? = null
    private var start = 0L
    private var bytes = 0L
    private var done = false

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
        network = null
    }

    override fun onTransferInitializing(
        source: DataSource,
        dataSpec: DataSpec,
        isNetwork: Boolean,
    ) = Unit
}
