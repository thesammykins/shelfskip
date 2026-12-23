package com.sammykins.player.shared

import coil3.SingletonImageLoader
import coil3.intercept.Interceptor
import coil3.memory.MemoryCache
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.size.Size
import coil3.size.pxOrElse
import com.sammykins.player.model.SizedArtwork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.math.ceil

// Few enough that cards of a similar size share a file. The last is a full 4K screen.
private val widths = intArrayOf(160, 240, 320, 480, 720, 960, 1280, 1920, 2560, 3840)

// A focused card draws 10% larger than it is laid out. Artwork from WIDE up is a hero, which doesn't.
private const val ZOOM = 1.1f
private const val WIDE = 1280

/**
 * Fetches server artwork at the pixels it is drawn at, instead of the size in the URL a screen asked for.
 * A copy already cached at that width or larger is used first. A smaller one is only used when the fetch fails.
 */
internal class ArtworkSizer(
    private val sized: (HttpUrl) -> SizedArtwork?,
) : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val asked = request.data as? String ?: return chain.proceed()
        val artwork = asked.toHttpUrlOrNull()?.let(sized) ?: return chain.proceed()

        val width = chain.size.width.pxOrElse { 0 }
        val height = chain.size.height.pxOrElse { 0 }
        // A crop can be taller than the artwork's shape, so its height decides the width.
        val drawn = maxOf(width, ceil(height * artwork.width / artwork.height.toFloat()).toInt())
        val enough = enoughFor(if (drawn > 0) drawn else artwork.width)

        // Coil would accept a small file decoded whole for any slot, so each width has its own memory entry.
        fun key(width: Int) = MemoryCache.Key(asked, mapOf("width" to width.toString()))
        val loader = SingletonImageLoader.get(request.context)

        suspend fun onDisk(from: List<Int>) =
            withContext(Dispatchers.IO) {
                from.firstOrNull { loader.diskCache?.openSnapshot(artwork.at(it))?.use { true } == true }
            }

        // Decode the pixels the zoom needs too.
        val zoom = if (drawn < WIDE) ZOOM else 1f
        val decode =
            if (width > 0 && height > 0) {
                Size(ceil(width * zoom).toInt(), ceil(height * zoom).toInt())
            } else {
                chain.size
            }

        suspend fun load(width: Int): ImageResult {
            val url = artwork.at(width)
            val sizedRequest =
                request
                    .newBuilder()
                    .data(url)
                    .diskCacheKey(url)
                    .memoryCacheKey(asked)
                    .memoryCacheKeyExtra("width", width.toString())
                    .build()
            return chain.withRequest(sizedRequest).withSize(decode).proceed()
        }

        val result =
            load(enough.firstOrNull { loader.memoryCache?.get(key(it)) != null } ?: onDisk(enough) ?: enough.first())
        if (result !is ErrorResult) return result
        // Offline, a soft poster saved for another screen or window beats an empty card.
        val smaller = onDisk(widths.filter { it < enough.first() }.reversed()) ?: return result
        return load(smaller)
    }
}

/**
 * The widths that cover artwork drawn [drawn] pixels wide, smallest first. The servers' WebP is softer than
 * JPEG at the same width, so small cards fetch half as much again.
 */
internal fun enoughFor(drawn: Int): List<Int> {
    val target = minOf(drawn * 1.5f, maxOf(960f, drawn * ZOOM)).coerceAtMost(maxOf(WIDE, drawn).toFloat())
    return widths.filter { it >= target }.ifEmpty { listOf(widths.last()) }
}
