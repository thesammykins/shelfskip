package com.sammykins.player.feature.player

import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.sammykins.player.model.Trickplay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Cuts single pictures out of Jellyfin's sheets. A whole sheet of 100 takes 23 MB once decoded, so this keeps the last
 * one as its JPEG and decodes only the picture on screen.
 */
internal class SeekPictures(
    private val layout: Trickplay,
    private val read: (sheet: Int) -> ByteArray,
) {
    private val turn = Mutex()
    private var sheet: Pair<Int, BitmapRegionDecoder>? = null

    fun index(ms: Long) = (ms / layout.intervalMs).coerceIn(0, layout.count - 1L).toInt()

    /** Null when the server can't supply it. Scrubbing works without one. */
    suspend fun at(index: Int): ImageBitmap? =
        turn.withLock {
            withContext(Dispatchers.IO) {
                try {
                    val each = layout.columns * layout.rows
                    val decoder = open(index / each)
                    val left = index % each % layout.columns * layout.width
                    val top = index % each / layout.columns * layout.height
                    val area = Rect(left, top, left + layout.width, top + layout.height)
                    decoder.decodeRegion(area, null)?.asImageBitmap()
                } catch (e: IOException) {
                    Log.w("Player", "Couldn't read the scrub pictures", e)
                    null
                } catch (e: IllegalArgumentException) {
                    Log.w("Player", "The scrub pictures don't match their layout", e)
                    null
                }
            }
        }

    private fun open(index: Int): BitmapRegionDecoder {
        sheet?.let { (number, decoder) -> if (number == index) return decoder }
        val bytes = read(index)
        val decoder =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                BitmapRegionDecoder.newInstance(bytes, 0, bytes.size)
            } else {
                @Suppress("DEPRECATION")
                BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false)
            }
        sheet?.second?.recycle()
        sheet = index to requireNotNull(decoder)
        return decoder
    }
}

/** The last picture stays until the next one is ready, so scrubbing never flashes. */
@Composable
internal fun SeekPicture(
    pictures: SeekPictures,
    ms: Long,
) {
    val index = pictures.index(ms)
    val image by produceState<ImageBitmap?>(null, pictures, index) { value = pictures.at(index) ?: value }
    image?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
}
