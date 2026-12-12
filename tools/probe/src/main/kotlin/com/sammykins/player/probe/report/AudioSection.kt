package com.sammykins.player.probe.report

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import org.json.JSONObject

/**
 * Output devices, where media is routed now, and which compressed formats the current route
 * accepts for passthrough: the inputs `core:playback` uses to choose passthrough or PCM.
 */
internal fun audioSection(context: Context): JSONObject {
    val audioManager = context.getSystemService(AudioManager::class.java)
    val media =
        AudioAttributes
            .Builder()
            .setUsage(
                AudioAttributes.USAGE_MEDIA,
            ).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
            .build()
    val section =
        JSONObject()
            .put("outputs", audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList().toJsonArray(::device))
            .put("outputSampleRate", audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE))
            .put("outputFramesPerBuffer", audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER))
            .put(
                "passthrough",
                passthroughFormats.toList().toJsonArray { (name, format) ->
                    passthrough(audioManager, media, name, format)
                },
            )
    if (Build.VERSION.SDK_INT >= 33) {
        section
            .put("mediaRoute", audioManager.getAudioDevicesForAttributes(media).toJsonArray { typeName(it.type) })
            .put(
                "directProfiles",
                audioManager.getDirectProfilesForAttributes(media).toJsonArray {
                    "${encodingName(
                        it.format,
                    )} channels=${it.channelMasks.joinToString()} rates=${it.sampleRates.joinToString()}"
                },
            )
    }
    if (Build.VERSION.SDK_INT >= 32) {
        val spatializer = audioManager.spatializer
        section.put(
            "spatializer",
            JSONObject()
                .put("level", spatializer.immersiveAudioLevel)
                .put("available", spatializer.isAvailable)
                .put("enabled", spatializer.isEnabled),
        )
    }
    return section
}

private fun device(device: AudioDeviceInfo) =
    JSONObject()
        .put("type", typeName(device.type))
        .put("productName", device.productName.toString())
        .put("encodings", device.encodings.toList().toJsonArray(::encodingName))
        .put("channelCounts", device.channelCounts.toList().toJsonArray { it })
        .put("sampleRates", device.sampleRates.toList().toJsonArray { it })

private fun passthrough(
    audioManager: AudioManager,
    media: AudioAttributes,
    name: String,
    format: AudioFormat,
): JSONObject {
    val json = JSONObject().put("format", name)
    @Suppress("DEPRECATION") // Reported next to its replacement, which needs 33.
    json.put("isDirectPlaybackSupported", AudioTrack.isDirectPlaybackSupported(format, media))
    if (Build.VERSION.SDK_INT >= 33) {
        val support = AudioManager.getDirectPlaybackSupport(format, media)
        json
            .put("offload", support and AudioManager.DIRECT_PLAYBACK_OFFLOAD_SUPPORTED != 0)
            .put("bitstream", support and AudioManager.DIRECT_PLAYBACK_BITSTREAM_SUPPORTED != 0)
    }
    return json
}

private fun format(
    encoding: Int,
    channelMask: Int,
    sampleRate: Int = 48_000,
) = AudioFormat
    .Builder()
    .setEncoding(encoding)
    .setChannelMask(channelMask)
    .setSampleRate(sampleRate)
    .build()

private val passthroughFormats =
    listOf(
        "AC-3 5.1" to format(AudioFormat.ENCODING_AC3, AudioFormat.CHANNEL_OUT_5POINT1),
        "E-AC-3 5.1" to format(AudioFormat.ENCODING_E_AC3, AudioFormat.CHANNEL_OUT_5POINT1),
        "E-AC-3 JOC (Atmos) 5.1" to format(AudioFormat.ENCODING_E_AC3_JOC, AudioFormat.CHANNEL_OUT_5POINT1),
        "DTS 5.1" to format(AudioFormat.ENCODING_DTS, AudioFormat.CHANNEL_OUT_5POINT1),
        "DTS-HD 7.1" to format(AudioFormat.ENCODING_DTS_HD, AudioFormat.CHANNEL_OUT_7POINT1_SURROUND),
        "TrueHD 7.1" to format(AudioFormat.ENCODING_DOLBY_TRUEHD, AudioFormat.CHANNEL_OUT_7POINT1_SURROUND, 192_000),
        "AC-4" to format(AudioFormat.ENCODING_AC4, AudioFormat.CHANNEL_OUT_5POINT1),
        "PCM 16-bit 7.1" to format(AudioFormat.ENCODING_PCM_16BIT, AudioFormat.CHANNEL_OUT_7POINT1_SURROUND),
        "PCM 16-bit stereo" to format(AudioFormat.ENCODING_PCM_16BIT, AudioFormat.CHANNEL_OUT_STEREO),
    )

private fun encodingName(encoding: Int) =
    when (encoding) {
        AudioFormat.ENCODING_PCM_16BIT -> "PCM 16"
        AudioFormat.ENCODING_PCM_FLOAT -> "PCM float"
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> "PCM 24"
        AudioFormat.ENCODING_PCM_32BIT -> "PCM 32"
        AudioFormat.ENCODING_AC3 -> "AC-3"
        AudioFormat.ENCODING_E_AC3 -> "E-AC-3"
        AudioFormat.ENCODING_E_AC3_JOC -> "E-AC-3 JOC"
        AudioFormat.ENCODING_DTS -> "DTS"
        AudioFormat.ENCODING_DTS_HD -> "DTS-HD"
        AudioFormat.ENCODING_DOLBY_TRUEHD -> "TrueHD"
        AudioFormat.ENCODING_AC4 -> "AC-4"
        AudioFormat.ENCODING_DOLBY_MAT -> "Dolby MAT"
        AudioFormat.ENCODING_IEC61937 -> "IEC 61937"
        else -> "encoding $encoding"
    }

private fun typeName(type: Int) =
    when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "built-in speaker"
        AudioDeviceInfo.TYPE_HDMI -> "HDMI"
        AudioDeviceInfo.TYPE_HDMI_ARC -> "HDMI ARC"
        AudioDeviceInfo.TYPE_HDMI_EARC -> "HDMI eARC"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "USB device"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB headset"
        AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB accessory"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth A2DP"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth SCO"
        AudioDeviceInfo.TYPE_BLE_HEADSET -> "BLE headset"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "wired headphones"
        AudioDeviceInfo.TYPE_LINE_DIGITAL -> "line digital"
        AudioDeviceInfo.TYPE_FM -> "FM"
        AudioDeviceInfo.TYPE_TELEPHONY -> "telephony"
        AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> "remote submix"
        else -> "type $type"
    }
