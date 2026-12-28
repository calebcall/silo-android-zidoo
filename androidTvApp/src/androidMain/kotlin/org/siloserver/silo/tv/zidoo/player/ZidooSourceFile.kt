package org.siloserver.silo.tv.zidoo.player

import org.siloserver.silo.model.playback.PlaybackSourceDescriptorV3
import java.util.Locale

/** Silo's description of the original file. Keep only bounded labels, never
 * the plan, source object, media ID, URL or arbitrary server text. */
internal data class ZidooSourceFile private constructor(
    val video: String?,
    val range: String?,
    val audio: String?,
    val bitrate: String?,
) {
    companion object {
        fun from(source: PlaybackSourceDescriptorV3, fileId: Int): ZidooSourceFile? {
            if (source.mediaFileId != null && source.mediaFileId != fileId) return null
            val container = when (source.container.key()) {
                "matroska", "mkv" -> "MKV"
                "mp4", "m4v" -> "MP4"
                "mpegts", "mpeg-ts", "ts" -> "MPEG-TS"
                "quicktime", "mov" -> "MOV"
                "webm" -> "WebM"
                "avi" -> "AVI"
                else -> null
            }
            val codec = when (source.videoCodec.key()) {
                "h265", "hevc", "h.265" -> "HEVC"
                "h264", "avc", "h.264" -> "H.264"
                "av1" -> "AV1"
                "vp9" -> "VP9"
                "mpeg2video", "mpeg2" -> "MPEG-2"
                "vc1" -> "VC-1"
                else -> null
            }
            val video = listOfNotNull(codec, container).joinToString(" · ").ifEmpty { null }
            val range = when (source.dynamicRange.key()) {
                "sdr" -> "SDR"
                "hdr10" -> "HDR10"
                "hdr10_plus", "hdr10+" -> "HDR10+"
                "hlg" -> "HLG"
                "dolby_vision" -> source.dolbyVisionProfile?.takeIf { it in 1..10 }
                    ?.let { "Dolby Vision P$it" } ?: "Dolby Vision"
                else -> null
            }
            val audio = when (source.audioCodec.key()) {
                "truehd" -> "TrueHD"
                "dts" -> "DTS"
                "dts_hd_ma", "dts-hd ma" -> "DTS-HD MA"
                "eac3", "e-ac-3" -> "Dolby Digital Plus"
                "ac3", "ac-3" -> "Dolby Digital"
                "aac" -> "AAC"
                "flac" -> "FLAC"
                "opus" -> "Opus"
                "mp3" -> "MP3"
                else -> null
            }
            val bitrate = source.bitrateKbps.takeIf { it in 1..1_000_000 }?.let {
                if (it < 1000) "$it kbps" else String.format(Locale.US, "%.1f Mbps", it / 1000.0)
            }
            if (video == null && range == null && audio == null && bitrate == null) return null
            return ZidooSourceFile(video, range, audio, bitrate)
        }

        private fun String?.key() = this?.takeIf { it.length <= 32 }?.trim()?.lowercase(Locale.US)
    }
}
