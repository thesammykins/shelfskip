package com.sammykins.player.feature.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.sammykins.player.jellyfin.JellyfinPlayback
import com.sammykins.player.playback.CastRelay
import com.sammykins.player.playback.OriginalPlayback
import kotlinx.coroutines.awaitCancellation
import java.io.Closeable
import java.net.Inet4Address

class CastStream(
    private val relay: CastRelay,
    internal val session: JellyfinPlayback? = null,
) : Closeable by relay {
    val url get() = relay.url
    val served get() = relay.served
    val contentType get() = relay.contentType
    val fragmentedMp4 get() = relay.fragmentedMp4
}

class CastQuality(
    val label: String,
    val detail: String,
    val format: Format,
    val playing: String = label,
    val open: ((Inet4Address) -> CastStream)?,
) {
    enum class Format { Mp4, WebM, Conversion, Unsupported }

    val preparationFailure get() =
        if (format ==
            Format.Conversion
        ) {
            CastState.Failure.Conversion
        } else {
            CastState.Failure.Unsupported
        }
}

enum class CastProtocol(
    val label: String,
) {
    Google("Google Cast"),
    AirPlay("AirPlay"),
}

/** Keep the identity, never the discovery callback. Routes can change while the dialog is open. */
internal class CastTarget(
    device: CastState.Device,
) {
    val name = device.name
    val protocol = device.protocol
    private val id = device.id
    var rejected by mutableStateOf(emptySet<CastQuality>())
    var error by mutableStateOf<String?>(null)

    fun find(state: CastState.Choosing) = state.devices.singleOrNull { it.protocol == protocol && it.id == id }

    fun initial(original: CastQuality) = original.takeIf { rejected.isEmpty() && unavailable(it) == null }

    fun unavailable(option: CastQuality): String? =
        when {
            option in rejected -> "Unavailable"
            option.open == null -> option.detail
            protocol == CastProtocol.AirPlay && option.format == CastQuality.Format.WebM -> "WebM · Needs conversion"
            else -> null
        }
}

/** One player entry owns the sender. Provider credentials stay behind the stream's call factory. */
class CastMedia(
    val qualities: List<CastQuality>,
    val title: String,
    val durationMs: Long,
    val local: OriginalPlayback,
    val bookmark: (Long) -> Unit,
    private val onFinished: (CastStream) -> Unit,
) {
    fun handoff(
        position: Long?,
        play: Boolean,
        finished: CastStream?,
    ) {
        if (finished != null) return onFinished(finished)
        if (position != null) {
            local.seekTo(position)
            bookmark(position)
        }
        if (play) local.play()
    }
}

sealed interface CastState {
    data object Local : CastState

    data class Device(
        val name: String,
        val id: String,
        val protocol: CastProtocol,
        val select: () -> Unit,
    )

    class Choosing(
        val devices: List<Device>,
        val searching: Boolean,
        /** Macs found that take AirPlay only from their owner's Apple devices, by name. None can be picked. */
        val ownerOnly: List<String> = emptyList(),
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

    /** The receiver asks for the password set in its AirPlay settings, once, and waits for it to be typed here. */
    class Password(
        val name: String,
        val rejected: Boolean,
        val submit: (String) -> Unit,
    ) : CastState

    data class Remote(
        val name: String,
        val positionMs: Long,
        val playing: Boolean,
        val stream: CastStream,
    ) : CastState

    enum class Failure : CastState {
        Network,
        Unsupported,
        Conversion,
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
    /** Looks for receivers without opening the picker, until cancelled, and says whether there is one. */
    val watch: suspend (found: (Boolean) -> Unit) -> Unit = { awaitCancellation() },
) {
    open var state by mutableStateOf<CastState>(CastState.Local)
    open var quality by mutableStateOf(qualities.first())
    open var switching by mutableStateOf(false)
    open var qualityFailed by mutableStateOf(false)

    internal var target by mutableStateOf<CastTarget?>(null)

    internal fun confirm(
        destination: CastTarget,
        option: CastQuality,
    ) {
        if (target !== destination || option !in qualities || destination.unavailable(option) != null ||
            switching
        ) {
            return
        }
        val current = state
        if (current is CastState.Choosing) {
            val device = destination.find(current) ?: return
            choose(option)
            device.select()
        } else if (current is CastState.Remote) {
            choose(option)
        }
    }

    internal fun retryQuality() {
        val destination = target ?: return
        destination.error =
            when (state) {
                CastState.Failure.Conversion -> "The server couldn’t convert this file."
                CastState.Failure.Unsupported -> "This receiver couldn’t play ${quality.label}."
                else -> return
            }
        destination.rejected += quality
        // A failed load ended the session. Find a fresh route, but never start it without confirmation.
        leave(true)
        discover()
    }
}
