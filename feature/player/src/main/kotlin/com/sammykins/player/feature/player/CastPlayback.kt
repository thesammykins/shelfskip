package com.sammykins.player.feature.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.sammykins.player.playback.CastRelay
import com.sammykins.player.playback.OriginalPlayback
import java.net.Inet4Address

class CastQuality(
    val label: String,
    val detail: String,
    val open: ((Inet4Address) -> CastRelay)?,
)

/** One player entry owns the sender. Provider credentials stay behind the stream's call factory. */
class CastMedia(
    val qualities: List<CastQuality>,
    val title: String,
    val durationMs: Long,
    val local: OriginalPlayback,
    val bookmark: (Long) -> Unit,
)

sealed interface CastState {
    data object Local : CastState

    class Device(
        val name: String,
        val select: () -> Unit,
    )

    class Choosing(
        val devices: List<Device>,
        val searching: Boolean,
    ) : CastState

    class Connecting(
        val name: String,
    ) : CastState

    data class Remote(
        val name: String,
        val positionMs: Long,
        val playing: Boolean,
    ) : CastState

    enum class Failure : CastState { Network, Unsupported, Permission, Lost, Unavailable }
}

class CastPlayback(
    val qualities: List<CastQuality>,
    val choose: (CastQuality) -> Unit,
    val discover: () -> Unit,
    val play: (Boolean) -> Unit,
    val seek: (Long) -> Unit,
    val leave: (resume: Boolean) -> Unit,
    val close: () -> Unit,
) {
    var state by mutableStateOf<CastState>(CastState.Local)
    var quality by mutableStateOf(qualities.first())
    var switching by mutableStateOf(false)
    var qualityFailed by mutableStateOf(false)
}
