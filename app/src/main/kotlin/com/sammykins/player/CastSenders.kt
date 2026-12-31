package com.sammykins.player

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import com.sammykins.player.feature.player.CastPlayback
import com.sammykins.player.feature.player.CastQuality
import com.sammykins.player.feature.player.CastState
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** One sender is used as it is, so the picker with AirPlay off is Google Cast's own. */
internal fun senders(all: List<CastPlayback>): CastPlayback? = if (all.size > 1) Senders(all) else all.firstOrNull()

/** One picker over several senders. The one whose receiver is picked takes over and the rest stop looking. */
private class Senders(
    private val all: List<CastPlayback>,
) : CastPlayback(
        qualities = all.first().qualities,
        choose = { quality -> all.forEach { it.choose(quality) } },
        discover = { all.forEach { it.discover() } },
        play = { playing -> all.forEach { it.play(playing) } },
        seek = { position -> all.forEach { it.seek(position) } },
        leave = { resume -> all.forEach { it.leave(resume) } },
        close = { all.forEach { it.close() } },
        watch = { found ->
            val seen = BooleanArray(all.size)
            coroutineScope {
                all.forEachIndexed { index, sender ->
                    launch {
                        sender.watch {
                            seen[index] = it
                            found(seen.any { one -> one })
                        }
                    }
                }
            }
        },
    ) {
    private val merged by derivedStateOf {
        val states = all.map { it.state }
        val lists = states.filterIsInstance<CastState.Choosing>()
        states.firstOrNull { it is CastState.Connecting || it is CastState.Code || it is CastState.Remote }
            ?: if (lists.isEmpty()) {
                states.firstOrNull { it != CastState.Local } ?: CastState.Local
            } else {
                val devices =
                    all.flatMap { sender ->
                        (sender.state as? CastState.Choosing)?.devices.orEmpty().map { device ->
                            device.copy(select = {
                                all.forEach { if (it !== sender) it.leave(false) }
                                device.select()
                            })
                        }
                    }
                CastState.Choosing(devices, lists.any { it.searching }, lists.flatMap { it.ownerOnly })
            }
    }

    override var state: CastState
        get() = merged
        set(value) {
            all.first().state = value
        }

    override var quality: CastQuality
        get() {
            // A failed scan stops accepting choices. Only a sender still in the picker knows the selection.
            val active = all.firstOrNull { it.state !is CastState.Failure && it.state != CastState.Local }
            return (active ?: all.firstOrNull { it.state != CastState.Local } ?: all.first()).quality
        }
        set(value) = all.forEach { it.quality = value }

    override var switching: Boolean
        get() = all.any { it.switching }
        set(value) = all.forEach { it.switching = value }

    override var qualityFailed: Boolean
        get() = all.any { it.qualityFailed }
        set(value) = all.forEach { it.qualityFailed = value }
}
