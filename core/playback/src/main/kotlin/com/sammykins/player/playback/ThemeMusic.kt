package com.sammykins.player.playback

import android.content.Context
import android.media.AudioManager
import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val VOLUME = 0.4f
private const val STEPS = 12

/**
 * Plays show [id]'s theme once while its page is open, quietly enough to talk over. It stays silent when the device
 * already plays something, and fades out when the page closes. [find] looks the theme up off the main thread.
 */
@Composable
fun ThemeMusic(
    id: String,
    calls: Call.Factory,
    find: () -> HttpUrl?,
) {
    val context = LocalContext.current.applicationContext
    val theme by rememberUpdatedState(find)
    var heard by rememberSaveable(id) { mutableStateOf(false) }
    LifecycleResumeEffect(id, calls) {
        val job =
            lifecycleScope.launch {
                // Someone passing through the page hears nothing.
                delay(1.seconds)
                if (heard || context.getSystemService(AudioManager::class.java).isMusicActive) return@launch
                val url =
                    try {
                        withContext(Dispatchers.IO) { theme() }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("ThemeMusic", "Couldn't find the theme", e)
                        null
                    } ?: return@launch
                heard = true
                playTheme(context, url, calls)
            }
        onPauseOrDispose { job.cancel() }
    }
}

@OptIn(UnstableApi::class)
private suspend fun playTheme(
    context: Context,
    url: HttpUrl,
    calls: Call.Factory,
) {
    val sound =
        AudioAttributes
            .Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
    val player =
        ExoPlayer
            .Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(calls)))
            // Gives way to a film or another app that starts playing.
            .setAudioAttributes(sound, true)
            .build()
    val done = CompletableDeferred<Unit>()
    player.addListener(
        object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) done.complete(Unit)
            }

            override fun onPlayWhenReadyChanged(
                playWhenReady: Boolean,
                reason: Int,
            ) {
                if (!playWhenReady) done.complete(Unit)
            }

            override fun onPlayerError(error: PlaybackException) {
                done.complete(Unit)
            }
        },
    )
    try {
        player.volume = 0f
        player.setMediaItem(MediaItem.fromUri(url.toString()))
        player.playWhenReady = true
        player.prepare()
        for (step in 1..STEPS) {
            player.volume = VOLUME * step / STEPS
            delay(80.milliseconds)
        }
        done.await()
    } finally {
        withContext(NonCancellable) {
            for (step in STEPS downTo 0) {
                if (!player.isPlaying) break
                player.volume = minOf(player.volume, VOLUME * step / STEPS)
                delay(40.milliseconds)
            }
            player.release()
        }
    }
}
