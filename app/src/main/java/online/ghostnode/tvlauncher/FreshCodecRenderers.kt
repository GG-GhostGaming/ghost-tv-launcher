package online.ghostnode.tvlauncher

import android.content.Context
import android.os.Handler
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener

/**
 * The player's renderers, with one change: when the video's output changes mid-play (the
 * full-screen video plane -> picture in picture's TextureView, and back), the decoder is
 * started again for the new output instead of being pointed at it.
 *
 * This TV's Realtek decoder accepts the switch but then keeps handing the TextureView a few
 * old frames in turn (measured build 150: the mini player flickered between earlier shots,
 * faster and faster, sound fine). A fresh decoder costs a moment of black, nothing else.
 */
@UnstableApi
class FreshCodecRenderers(ctx: Context) : DefaultRenderersFactory(ctx) {
    /**
     * Video decoders, the chip's first. Which one a video gets is decided per video in the
     * renderer ([decoderFor]): the chip whenever it can play the video, natively or told on its
     * side; Android's software decoder (c2.android.*) only for a video the chip can't play
     * either way and that has no smaller version (measured build 177: the software decoder
     * picked for 2160x3840 60 fps dropped 180 frames in 0.7 s, the "random lag").
     */
    private val hardwareFirst = MediaCodecSelector { mime, secure, tunneling ->
        val all = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
        if (!androidx.media3.common.MimeTypes.isVideo(mime)) return@MediaCodecSelector all
        val hw = all.filter { isChip(it) }
        // Jellyfin: the chip only (a file it can't take fails, and the player has the server convert it).
        if (!pluginMode) hw.ifEmpty { all } else hw + (all - hw.toSet())
    }
    companion object {
        /** This TV's Realtek video decoders: 4096x2176 (media_codecs_realtek_video_c2_4k_9.xml). */
        const val MAX_W = 4096
        const val MAX_H = 2176

        /**
         * Upright videos taller than the chip's 2176 (upright 4K/1440p, any shape: 9:16, 4:5,
         * 3:4...) on the hardware decoder, told the video is on its side. Measured on this TV
         * (RTD6748): told the real 2160x3840, the driver refuses the setup or every frame fails
         * (builds 183-190); told 3840x2160 with its frame compression off, it decodes and shows
         * the real upright picture (build 192, checked on screen). The picture's shape comes from
         * the stream itself (PlayerActivity), since the driver then reports the landscape size.
         * Any video it still refuses plays one size down, for that player only ([refused]).
         * Off for comparison with the adb hook rotated_hw_mode 0.
         */
        @Volatile var rotatedHw = true
        /**
         * Plugin videos (YouTube, YouTube Music, the test clips): upright sizes told on their side,
         * and the software decoder as the last resort. Off for Jellyfin, which has its own: a
         * file the chip can't play is converted by the server (PlayerActivity.onPlayerError).
         */
        @Volatile var pluginMode = true
        @Volatile var enabled = true          // the adb hook's setting; [refused] lasts one player
        /**
         * Frame compression off for these streams (adb hook upright_compress_off). Off by default:
         * measured build 194, every upright shape plays told on its side with compression on,
         * and with it off 2160x4096 failed.
         */
        @Volatile var compressOff = false
        fun load(ctx: Context, plugin: Boolean) { logVendor(); pluginMode = plugin; rotatedHw = enabled && plugin
            ctx.getSharedPreferences("player", Context.MODE_PRIVATE).edit().remove("rotated_hw_try").apply() }
        fun refused(ctx: Context) { rotatedHw = false }

        /** Too tall for the chip, but fits turned on its side: told to the decoder on its side. */
        fun toldSideways(w: Int, h: Int) = h > MAX_H && h > w && w <= MAX_H && h <= MAX_W

        /** The decoder's vendor settings (Android 12+), logged once, for the upright-4K work. */
        @Volatile private var vendorLogged = false
        fun logVendor() {
            if (vendorLogged || android.os.Build.VERSION.SDK_INT < 31) return
            vendorLogged = true
            kotlin.concurrent.thread(name = "codec-params") { runCatching {
                val codec = android.media.MediaCodec.createByCodecName("c2.realtek.video.av1.decoder")
                try {
                val names = codec.supportedVendorParameters
                android.util.Log.i("GhostPlayer", "decoder ${codec.name} vendor parameters (${names.size}): ${names.joinToString()}")
                names.chunked(20).forEach { part -> runCatching {
                    android.util.Log.i("GhostPlayer", "vendor: " + part.joinToString { n -> "$n=" + (codec.getParameterDescriptor(n)?.type ?: "?") })
                } }
                } finally { codec.release() }
            }.onFailure { android.util.Log.w("GhostPlayer", "vendor parameters", it) } }
        }
    }
    private fun isChip(i: androidx.media3.exoplayer.mediacodec.MediaCodecInfo) = i.hardwareAccelerated && !i.softwareOnly && !isSoftwareName(i.name)

    /**
     * How the chip can play this video: 1 natively, 2 told on its side, 0 not at all. By the
     * chip's measured limits (4096x2176), not Android's capability check, which is wrong both
     * ways here (measured build 196): it refuses 4096x2160 ("sizeAndRate.cover", the chip
     * plays it told on its side) and passes 2400x3200 (the chip refuses it).
     */
    private fun chipFit(infos: List<androidx.media3.exoplayer.mediacodec.MediaCodecInfo>, f: androidx.media3.common.Format): Int {
        if (infos.none { isChip(it) }) return 0
        if (f.width <= 0 || f.height <= 0) return 1
        if (f.width <= MAX_W && f.height <= MAX_H) return 1
        if (rotatedHw && toldSideways(f.width, f.height)) return 2
        return 0
    }

    private fun isSoftwareName(n: String) = n.startsWith("c2.android.") || n.startsWith("OMX.google.") || n.startsWith("c2.google.")

    override fun buildVideoRenderers(
        context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector, enableDecoderFallback: Boolean,
        eventHandler: Handler, eventListener: VideoRendererEventListener, allowedVideoJoiningTimeMs: Long, out: ArrayList<Renderer>,
    ) {
        super.buildVideoRenderers(context, extensionRendererMode, hardwareFirst, enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs, out)
        val i = out.indexOfFirst { it is MediaCodecVideoRenderer }
        if (i < 0) return
        val adapters = codecAdapterFactory
        out[i] = object : MediaCodecVideoRenderer(context, adapters, hardwareFirst, allowedVideoJoiningTimeMs,
            enableDecoderFallback, eventHandler, eventListener, MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY) {
            override fun codecNeedsSetOutputSurfaceWorkaround(name: String): Boolean = true

            /**
             * The decoder's memory is reserved for the largest size the stream could switch to
             * (max-width/max-height), counted over every version of the video, even ones never
             * picked. For an upright 4K Short that's 2160x3840, and this TV's Realtek driver
             * rejects any reservation taller than 2176 ("C2_VDEC: configure reference mode
             * fail", measured build 184), after which every frame fails, even the 608x1080 start.
             * So the reservation is never taller than 2176: the same area turned on its side
             * (up to 4096 wide), which is how the chip lays out its own 4K.
             */
            override fun getMediaFormat(format: androidx.media3.common.Format, codecMimeType: String, codecMaxValues: MediaCodecVideoRenderer.CodecMaxValues,
                codecOperatingRate: Float, deviceNeedsNoPostProcessWorkaround: Boolean, tunnelingAudioSessionId: Int): android.media.MediaFormat {
                val mf = super.getMediaFormat(format, codecMimeType, codecMaxValues, codecOperatingRate, deviceNeedsNoPostProcessWorkaround, tunnelingAudioSessionId)
                val w = if (mf.containsKey(android.media.MediaFormat.KEY_MAX_WIDTH)) mf.getInteger(android.media.MediaFormat.KEY_MAX_WIDTH) else 0
                val h = if (mf.containsKey(android.media.MediaFormat.KEY_MAX_HEIGHT)) mf.getInteger(android.media.MediaFormat.KEY_MAX_HEIGHT) else 0
                if (rotatedHw && h > MAX_H) {
                    // The chip stores frames compressed; locking a buffer "for compress header" is what
                    // failed for 2160x3840 (build 187). Its own switch to store them plain:
                    if (compressOff) mf.setInteger("vendor.realtek.disable-compress", 1)
                    // Starting straight at an upright size, the driver refuses the setup (build 189):
                    // tell it the size on its side; the picture keeps the real shape (PlayerActivity).
                    val fw = mf.getInteger(android.media.MediaFormat.KEY_WIDTH); val fh = mf.getInteger(android.media.MediaFormat.KEY_HEIGHT)
                    if (toldSideways(fw, fh)) { mf.setInteger(android.media.MediaFormat.KEY_WIDTH, fh); mf.setInteger(android.media.MediaFormat.KEY_HEIGHT, fw)
                        android.util.Log.i("GhostPlayer", "upright: told the decoder ${fh}x$fw (really ${fw}x$fh), compression ${if (compressOff) "off" else "on"}") }
                    else android.util.Log.i("GhostPlayer", "upright stream up to ${w}x$h: compression ${if (compressOff) "off" else "on"}")
                }
                if (h > MAX_H) {
                    val nw = minOf(MAX_W, maxOf(w, h)); val nh = MAX_H
                    mf.setInteger(android.media.MediaFormat.KEY_MAX_WIDTH, nw); mf.setInteger(android.media.MediaFormat.KEY_MAX_HEIGHT, nh)
                    android.util.Log.i("GhostPlayer", "decoder reservation ${w}x$h -> ${nw}x$nh (driver takes at most $MAX_H tall)")
                }
                return mf
            }

            /**
             * Upright 4K (2160x3840, YouTube Shorts) on the chip: its decoders declare 4096x2176
             * with no "can-swap-width-height", so Android calls upright 4K too tall, though it's
             * the same number of pixels as the 3840x2160 the chip plays at 60 fps. Tried on the
             * hardware decoder anyway; if the chip refuses it, [rotatedHw] goes off (remembered)
             * and the player drops to 1080x1920 (PlayerActivity.onPlayerError).
             */
            /**
             * The decoder for this video: the chip's when it can play it (natively, or told on
             * its side), else the software decoder (a size the chip can't take either way, e.g.
             * 2400x3200: more than 2176 on both sides; measured build 194, the chip refuses it).
             */
            override fun getDecoderInfos(selector: MediaCodecSelector, format: androidx.media3.common.Format, requiresSecureDecoder: Boolean): List<androidx.media3.exoplayer.mediacodec.MediaCodecInfo> {
                val all = super.getDecoderInfos(selector, format, requiresSecureDecoder)
                if (!androidx.media3.common.MimeTypes.isVideo(format.sampleMimeType)) return all
                val hw = all.filter { isChip(it) }; val sw = all - hw.toSet()
                val fit = chipFit(all, format)
                if (format.width > 0) android.util.Log.i("GhostPlayer", "decoder for ${format.width}x${format.height}: " +
                    when (fit) { 1 -> "chip"; 2 -> "chip, told on its side"; else -> if (sw.isEmpty()) "chip (nothing else)" else "software (the chip can't take this size either way)" })
                return if (fit > 0 || sw.isEmpty()) hw + sw else sw + hw
            }

            override fun supportsFormat(selector: MediaCodecSelector, format: androidx.media3.common.Format): Int {
                val r0 = super.supportsFormat(selector, format)
                // A size only the software decoder takes counts as too big, so a smaller version
                // the chip plays is picked when there is one (it's still played if it's the only one).
                val infos = runCatching { selector.getDecoderInfos(format.sampleMimeType ?: "", false, false) }.getOrDefault(emptyList())
                val r = if (androidx.media3.common.MimeTypes.isVideo(format.sampleMimeType) && format.width > 0 &&
                    androidx.media3.exoplayer.RendererCapabilities.getFormatSupport(r0) == androidx.media3.common.C.FORMAT_HANDLED && chipFit(infos, format) == 0 && infos.any { isChip(it) })
                    (r0 and androidx.media3.exoplayer.RendererCapabilities.FORMAT_SUPPORT_MASK.inv()) or androidx.media3.common.C.FORMAT_EXCEEDS_CAPABILITIES
                else r0
                if (!rotatedHw || androidx.media3.exoplayer.RendererCapabilities.getFormatSupport(r) == androidx.media3.common.C.FORMAT_HANDLED) return r
                if (format.width <= 0 || !toldSideways(format.width, format.height)) return r
                val hw = runCatching { selector.getDecoderInfos(format.sampleMimeType ?: return r, false, false) }.getOrNull()?.firstOrNull() ?: return r
                if (!hw.hardwareAccelerated) return r
                val fps = if (format.frameRate > 0) format.frameRate.toDouble() else 30.0
                // Fits once turned on its side (2160x3840 -> 3840x2160)?
                if (!hw.isVideoSizeAndRateSupportedV21(format.height, format.width, fps)) return r
                val tunnel = if (hw.tunneling) androidx.media3.exoplayer.RendererCapabilities.TUNNELING_SUPPORTED else 0
                return (r and (androidx.media3.exoplayer.RendererCapabilities.FORMAT_SUPPORT_MASK or androidx.media3.exoplayer.RendererCapabilities.TUNNELING_SUPPORT_MASK).inv()) or
                    androidx.media3.common.C.FORMAT_HANDLED or tunnel
            }
        }
    }
}
