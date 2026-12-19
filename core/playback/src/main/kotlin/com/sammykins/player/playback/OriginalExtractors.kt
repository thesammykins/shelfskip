package com.sammykins.player.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.ForwardingExtractorsFactory
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mkv.MatroskaExtractor
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegSubtitleExtractorsFactory

@OptIn(UnstableApi::class)
internal class OriginalExtractors : ForwardingExtractorsFactory(FfmpegSubtitleExtractorsFactory()) {
    override fun createExtractors(
        uri: Uri,
        responseHeaders: Map<String, List<String>>,
    ): Array<Extractor> =
        super.createExtractors(uri, responseHeaders).apply {
            forEachIndexed { index, extractor ->
                if (extractor.underlyingImplementation is MatroskaExtractor) this[index] = MatroskaPreroll(extractor)
            }
        }
}

// Media3 already marks non-reference HEVC pictures in MP4, but not in Matroska.
@OptIn(UnstableApi::class)
private class MatroskaPreroll(
    extractor: Extractor,
) : ForwardingExtractor(extractor) {
    private var targetUs = 0L

    override fun seek(
        position: Long,
        timeUs: Long,
    ) {
        targetUs = timeUs
        super.seek(position, timeUs)
    }

    override fun init(output: ExtractorOutput) {
        super.init(
            object : ForwardingExtractorOutput(output) {
                override fun track(
                    id: Int,
                    type: Int,
                ): TrackOutput {
                    val track = super.track(id, type)
                    return if (type == C.TRACK_TYPE_VIDEO) Video(track) else track
                }
            },
        )
    }

    private inner class Video(
        output: TrackOutput,
    ) : ForwardingTrackOutput(output) {
        private var hevc = false
        private var sampleSize = 0
        private var disposable = false

        override fun format(format: Format) {
            hevc = format.sampleMimeType == MimeTypes.VIDEO_H265 && format.drmInitData == null
            super.format(format)
        }

        override fun sampleData(
            data: ParsableByteArray,
            length: Int,
        ) {
            // Each new start code supersedes any partial payload left by a cancelled seek.
            sampleSize = 0
            disposable = false
            super.sampleData(data, length)
        }

        override fun sampleData(
            input: DataReader,
            length: Int,
            allowEndOfInput: Boolean,
        ): Int {
            if (!hevc || targetUs <= 0 || sampleSize != 0) return super.sampleData(input, length, allowEndOfInput)
            // MatroskaExtractor emits a four-byte start code, then reads the NAL payload.
            sampleSize = length + 4
            val reader =
                DataReader { bytes, offset, count ->
                    val read = input.read(bytes, offset, count)
                    // Single-layer TRAIL_N, TSA_N, STSA_N, RADL_N or RASL_N only.
                    disposable = read >= 2 && bytes[offset].toInt() in 0..16 step 4 && bytes[offset + 1].toInt() in 1..7
                    read
                }
            return super.sampleData(reader, length, allowEndOfInput)
        }

        override fun sampleMetadata(
            timeUs: Long,
            flags: Int,
            size: Int,
            offset: Int,
            cryptoData: TrackOutput.CryptoData?,
        ) {
            // Pass through laced blocks, multiple NALs (including HDR metadata) and keyframes.
            val skip =
                disposable && size == sampleSize && offset == 0 && flags == 0 && cryptoData == null && timeUs < targetUs
            sampleSize = 0
            disposable = false
            if (timeUs >= targetUs) targetUs = 0
            super.sampleMetadata(timeUs, if (skip) C.BUFFER_FLAG_NOT_DEPENDED_ON else flags, size, offset, cryptoData)
        }
    }
}
