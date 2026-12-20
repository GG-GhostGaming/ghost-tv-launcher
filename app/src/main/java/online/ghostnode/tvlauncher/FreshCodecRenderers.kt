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
     * Video only ever goes to the hardware decoder when the chip has one for that codec.
     * Otherwise a stream the chip can't take (YouTube's 2160x3840 60 fps AV1 Shorts, measured
     * build 177: "Format exceeds selected codec's capabilities", 180 frames dropped in 0.7 s)
     * counts as playable by Android's software decoder (c2.android.*), the player picks it, and
     * this TV's CPU can't keep up: the "some videos are laggy" lag. With software decoders
     * hidden, such a stream counts as unsupported and the next quality down is picked.
     * A codec with no hardware decoder at all (rare) still gets the software one.
     */
    private val hardwareFirst = MediaCodecSelector { mime, secure, tunneling ->
        val all = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
        if (!androidx.media3.common.MimeTypes.isVideo(mime)) return@MediaCodecSelector all
        val hw = all.filter { it.hardwareAccelerated && !it.softwareOnly && !isSoftwareName(it.name) }
        hw.ifEmpty { all }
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
        }
    }
}
