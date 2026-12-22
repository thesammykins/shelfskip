package com.sammykins.player.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec

@OptIn(UnstableApi::class)
internal class LiveSource(
    private val buffer: LiveBuffer,
    private val atMs: Long,
) : BaseDataSource(false) {
    private var location: Uri? = null
    private var position = 0L
    private val base by lazy { buffer.offset(atMs) }

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        position = base + dataSpec.position
        location = dataSpec.uri
        transferStarted(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }

    override fun getUri() = location

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val count = this.buffer.read(position, buffer, offset, length)
        if (count > 0) {
            position += count
            bytesTransferred(count)
        }
        return count
    }

    override fun close() {
        if (location != null) transferEnded()
        location = null
    }
}
