package com.sammykins.player.probe.report

import android.annotation.SuppressLint
import android.media.MediaCodecInfo
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import org.json.JSONObject

/**
 * Every decoder the platform lists, including secure ones, with its profiles. Dolby Vision and
 * HDR profiles are named; other profiles are the raw `CodecProfileLevel` values.
 */
internal fun decoderSection(): JSONObject {
    val decoders = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.filterNot { it.isEncoder }
    return JSONObject().put("decoders", decoders.toJsonArray(::decoder))
}

private fun decoder(info: MediaCodecInfo) =
    JSONObject()
        .put("name", info.name)
        .put("canonicalName", info.canonicalName)
        .put("hardware", info.isHardwareAccelerated)
        .put("softwareOnly", info.isSoftwareOnly)
        .put("vendor", info.isVendor)
        .put("alias", info.isAlias)
        .put("types", info.supportedTypes.toList().toJsonArray { type(info, it) })

private fun type(
    info: MediaCodecInfo,
    mimeType: String,
): JSONObject {
    val caps = info.getCapabilitiesForType(mimeType)
    val json =
        JSONObject()
            .put("type", mimeType)
            .put(
                "profiles",
                caps.profileLevels
                    .map { profileName(mimeType, it.profile) }
                    .distinct()
                    .toJsonArray { it },
            ).put("maxInstances", caps.maxSupportedInstances)
            .put("tunneled", caps.isFeatureSupported(CodecCapabilities.FEATURE_TunneledPlayback))
            .put("secure", caps.isFeatureSupported(CodecCapabilities.FEATURE_SecurePlayback))
            .put("adaptive", caps.isFeatureSupported(CodecCapabilities.FEATURE_AdaptivePlayback))
    caps.videoCapabilities?.let { video ->
        json.put(
            "video",
            JSONObject()
                .put("widths", video.supportedWidths.toString())
                .put("heights", video.supportedHeights.toString())
                .put("2160p60", video.areSizeAndRateSupported(UHD_WIDTH, UHD_HEIGHT, 60.0))
                .put("2160p24", video.areSizeAndRateSupported(UHD_WIDTH, UHD_HEIGHT, 24.0))
                .put("1080p60", video.areSizeAndRateSupported(FHD_WIDTH, FHD_HEIGHT, 60.0))
                .put("performancePoints", video.supportedPerformancePoints?.toJsonArray { it.toString() }),
        )
    }
    caps.audioCapabilities?.let { audio ->
        json.put(
            "audio",
            JSONObject()
                .put("maxChannels", audio.maxInputChannelCount)
                .put("sampleRates", audio.supportedSampleRateRanges.joinToString { it.toString() }),
        )
    }
    return json
}

/** Names the profiles that decide HDR and Dolby Vision handling; leaves the rest as numbers. */
private fun profileName(
    mimeType: String,
    profile: Int,
): String =
    when (mimeType) {
        "video/dolby-vision" -> dolbyVisionProfiles[profile]
        "video/hevc" -> hevcProfiles[profile]
        "video/av01" -> av1Profiles[profile]
        "video/x-vnd.on2.vp9" -> vp9Profiles[profile]
        "video/avc" -> avcProfiles[profile]
        else -> null
    } ?: profile.toString()

// Profile constants are plain numbers, so naming them is safe on every version.
@SuppressLint("InlinedApi")
private val dolbyVisionProfiles =
    mapOf(
        CodecProfileLevel.DolbyVisionProfileDvavPer to "dvav.per (profile 0)",
        CodecProfileLevel.DolbyVisionProfileDvavPen to "dvav.pen (profile 1)",
        CodecProfileLevel.DolbyVisionProfileDvheDer to "dvhe.der (profile 2)",
        CodecProfileLevel.DolbyVisionProfileDvheDen to "dvhe.den (profile 3)",
        CodecProfileLevel.DolbyVisionProfileDvheDtr to "dvhe.dtr (profile 4)",
        CodecProfileLevel.DolbyVisionProfileDvheStn to "dvhe.stn (profile 5)",
        CodecProfileLevel.DolbyVisionProfileDvheDth to "dvhe.dth (profile 6)",
        CodecProfileLevel.DolbyVisionProfileDvheDtb to "dvhe.dtb (profile 7)",
        CodecProfileLevel.DolbyVisionProfileDvheSt to "dvhe.st (profile 8)",
        CodecProfileLevel.DolbyVisionProfileDvavSe to "dvav.se (profile 9)",
        CodecProfileLevel.DolbyVisionProfileDvav110 to "dav1.10 (profile 10)",
    )

private val hevcProfiles =
    mapOf(
        CodecProfileLevel.HEVCProfileMain to "Main",
        CodecProfileLevel.HEVCProfileMain10 to "Main10",
        CodecProfileLevel.HEVCProfileMainStill to "MainStill",
        CodecProfileLevel.HEVCProfileMain10HDR10 to "Main10 HDR10",
        CodecProfileLevel.HEVCProfileMain10HDR10Plus to "Main10 HDR10+",
    )

private val av1Profiles =
    mapOf(
        CodecProfileLevel.AV1ProfileMain8 to "Main8",
        CodecProfileLevel.AV1ProfileMain10 to "Main10",
        CodecProfileLevel.AV1ProfileMain10HDR10 to "Main10 HDR10",
        CodecProfileLevel.AV1ProfileMain10HDR10Plus to "Main10 HDR10+",
    )

private val vp9Profiles =
    mapOf(
        CodecProfileLevel.VP9Profile0 to "Profile0",
        CodecProfileLevel.VP9Profile1 to "Profile1",
        CodecProfileLevel.VP9Profile2 to "Profile2",
        CodecProfileLevel.VP9Profile3 to "Profile3",
        CodecProfileLevel.VP9Profile2HDR to "Profile2 HDR",
        CodecProfileLevel.VP9Profile3HDR to "Profile3 HDR",
        CodecProfileLevel.VP9Profile2HDR10Plus to "Profile2 HDR10+",
        CodecProfileLevel.VP9Profile3HDR10Plus to "Profile3 HDR10+",
    )

private val avcProfiles =
    mapOf(
        CodecProfileLevel.AVCProfileBaseline to "Baseline",
        CodecProfileLevel.AVCProfileConstrainedBaseline to "ConstrainedBaseline",
        CodecProfileLevel.AVCProfileMain to "Main",
        CodecProfileLevel.AVCProfileHigh to "High",
        CodecProfileLevel.AVCProfileConstrainedHigh to "ConstrainedHigh",
        CodecProfileLevel.AVCProfileHigh10 to "High10",
        CodecProfileLevel.AVCProfileHigh422 to "High422",
        CodecProfileLevel.AVCProfileHigh444 to "High444",
    )

private const val UHD_WIDTH = 3840
private const val UHD_HEIGHT = 2160
private const val FHD_WIDTH = 1920
private const val FHD_HEIGHT = 1080
