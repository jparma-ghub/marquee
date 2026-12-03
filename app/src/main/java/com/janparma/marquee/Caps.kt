@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.janparma.marquee

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import android.view.Display
import android.view.WindowManager
import androidx.media3.common.C
import androidx.media3.exoplayer.audio.AudioCapabilities
import org.json.JSONObject

/** Reports what this TV can decode in hardware, so the interface can pick a player before playback starts. */
object Caps {

    fun detect(ctx: Context): JSONObject {
        val decoders = try {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }
        } catch (e: Exception) { emptyList() }

        fun has(mime: String, test: (MediaCodecInfo.CodecCapabilities) -> Boolean = { true }): Boolean =
            decoders.any { info ->
                info.supportedTypes.any { it.equals(mime, ignoreCase = true) } &&
                    try { test(info.getCapabilitiesForType(mime)) } catch (e: Exception) { false }
            }

        val hevc4k = has("video/hevc") { it.videoCapabilities?.isSizeSupported(3840, 2160) == true }
        val hevc10 = has("video/hevc") { c ->
            c.profileLevels.any {
                it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 ||
                    it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10
            }
        }
        val dv = has("video/dolby-vision")
        val av1 = has("video/av01")

        @Suppress("DEPRECATION")
        val display: Display? = (ctx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay
        val hdrTypes = display?.hdrCapabilities?.supportedHdrTypes ?: IntArray(0)
        val hdr10 = hdrTypes.contains(Display.HdrCapabilities.HDR_TYPE_HDR10)
        val dvDisplay = hdrTypes.contains(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION)

        @Suppress("DEPRECATION")
        val audio = AudioCapabilities.getCapabilities(ctx)
        val pass = JSONObject()
            .put("ac3", audio.supportsEncoding(C.ENCODING_AC3))
            .put("eac3", audio.supportsEncoding(C.ENCODING_E_AC3))
            .put("dts", audio.supportsEncoding(C.ENCODING_DTS))
            .put("truehd", audio.supportsEncoding(C.ENCODING_DOLBY_TRUEHD))

        return JSONObject()
            .put("hevc", hevc4k)
            .put("hevc10", hevc10)
            .put("dv", dv && dvDisplay)
            .put("av1", av1)
            .put("hdr10", hdr10)
            .put("passthrough", pass)
            .put("ffmpeg", true)
            .put("device", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
    }
}
