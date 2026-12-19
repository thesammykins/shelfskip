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
        /** What kind of receiver it is, when the picker lists more than one kind. */
        val detail: String? = null,
        val select: () -> Unit,
    )

    class Choosing(
        val devices: List<Device>,
        val searching: Boolean,
    ) : CastState

    class Connecting(
        val name: String,
    ) : CastState

    /** The receiver shows a code on its own screen, once, and waits for the viewer to type it here. */
    class Code(
        val name: String,
        val rejected: Boolean,
        val submit: (String) -> Unit,
    ) : CastState

    data class Remote(
        val name: String,
        val positionMs: Long,
        val playing: Boolean,
    ) : CastState

    enum class Failure : CastState {
        Network,
        Unsupported,
        Permission,
        Lost,
        Unavailable,

        /** Nobody at the receiver accepted this sender. */
        Refused,

        /** The receiver is taking no codes for now, as after several wrong ones. */
        Busy,
    }
}

/** Open so `app` can offer the receivers of two senders in one picker. */
open class CastPlayback(
    val qualities: List<CastQuality>,
    val choose: (CastQuality) -> Unit,
    val discover: () -> Unit,
    val play: (Boolean) -> Unit,
    val seek: (Long) -> Unit,
    val leave: (resume: Boolean) -> Unit,
    val close: () -> Unit,
) {
    open var state by mutableStateOf<CastState>(CastState.Local)
    open var quality by mutableStateOf(qualities.first())
    open var switching by mutableStateOf(false)
    open var qualityFailed by mutableStateOf(false)
}
