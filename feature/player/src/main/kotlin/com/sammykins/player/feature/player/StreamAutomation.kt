package com.sammykins.player.feature.player

import com.sammykins.player.model.ConversionPermission
import com.sammykins.player.model.ConversionRule
import com.sammykins.player.model.DirectStream
import com.sammykins.player.model.StreamConversion
import com.sammykins.player.model.StreamLimit
import com.sammykins.player.model.StreamProfile
import com.sammykins.player.playback.Incompatibility
import com.sammykins.player.playback.PlaybackState
import com.sammykins.player.playback.PlaybackTrack
import com.sammykins.player.playback.Rebuffer
import com.sammykins.player.playback.incompatibleOriginal

class ConversionControls(
    val settings: StreamConversion,
    val save: suspend (ConversionRule, ConversionPermission) -> Unit,
)

internal sealed class ConversionReason(
    val rule: ConversionRule,
) {
    class Incompatible(
        val problem: Incompatibility,
    ) : ConversionReason(ConversionRule.Compatibility)

    class SlowStream(
        val measured: Rebuffer.Measurement,
        val originalKbps: Int,
    ) : ConversionReason(ConversionRule.AutoQuality) {
        fun fits(limit: StreamLimit) =
            maxOf(measured.firstKbps, measured.secondKbps) < originalKbps &&
                limit.kbps <= minOf(measured.firstKbps, measured.secondKbps) * 4 / 5
    }
}

internal class ConversionOffer(
    val quality: StreamQuality,
    val reason: ConversionReason,
    val audio: PlaybackTrack?,
    val subtitle: PlaybackTrack?,
    val ask: Boolean,
) {
    fun stillApplies(
        state: PlaybackState,
        stall: Rebuffer?,
    ) = when (reason) {
        is ConversionReason.Incompatible -> state.incompatibleOriginal == reason.problem
        is ConversionReason.SlowStream -> state == PlaybackState.Loading && stall === reason.measured.stall
    }
}

/** One viewing. Only a network downgrade can be reversed without a manual choice. */
internal class StreamAutomation(
    private var settings: StreamConversion,
) {
    private var finished = false
    private val offered = mutableSetOf<ConversionRule>()
    private var pending: ConversionOffer? = null
    var returnDelayMs: Long? = null
        private set

    fun consider(
        current: StreamQuality,
        state: PlaybackState,
        measurement: Rebuffer.Measurement?,
        audio: PlaybackTrack?,
        subtitle: PlaybackTrack?,
        stereo: Boolean,
    ): ConversionOffer? {
        val part = current.part
        if (finished || current.profile != null || stereo) return null
        val sound = part.conversionAudio(audio, subtitle) ?: return null
        val problem = state.incompatibleOriginal
        val reason: ConversionReason
        val profile: StreamProfile
        if (problem != null) {
            reason = ConversionReason.Incompatible(problem)
            val copy =
                when (problem) {
                    Incompatibility.Container, Incompatibility.Audio -> {
                        DirectStream.forPart(part, sound, audioFailed = problem == Incompatibility.Audio)
                    }

                    else -> {
                        null
                    }
                }
            val video = part.fileVideo ?: return null
            profile = copy ?: StreamLimit.entries.lastOrNull { it.width >= video.width && it.height >= video.height }
                ?: StreamLimit.FullHD
        } else {
            if (state != PlaybackState.Loading || measurement == null || audio == null) return null
            val original = part.averageKbps ?: return null
            reason = ConversionReason.SlowStream(measurement, original)
            profile = StreamLimit.entries.firstOrNull { reason.fits(it) && it.reduces(part) } ?: return null
        }
        val permission = settings[reason.rule]
        if (permission == ConversionPermission.Off || !offered.add(reason.rule)) return null
        return ConversionOffer(
            StreamQuality(part, profile),
            reason,
            audio,
            subtitle,
            permission == ConversionPermission.Ask,
        ).also { pending = it }
    }

    fun take(
        offer: ConversionOffer,
        allowed: Boolean,
        active: Boolean = true,
    ): Boolean {
        if (pending !== offer) return false
        pending = null
        if (allowed && !active && offer.reason is ConversionReason.SlowStream) {
            // Consent outlives the stall. No conversion has been requested yet.
            settings = settings.copy(autoQuality = ConversionPermission.On)
            offered.remove(ConversionRule.AutoQuality)
            return false
        }
        finished = allowed
        if (allowed && offer.reason is ConversionReason.SlowStream) returnDelayMs = 60_000L
        return allowed
    }

    fun deferReturn() {
        returnDelayMs = returnDelayMs?.let { minOf(it * 2, 480_000L) }
    }

    fun finish() {
        returnDelayMs = null
        finished = true
        pending = null
    }
}
