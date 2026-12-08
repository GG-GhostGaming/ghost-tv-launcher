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
    override fun buildVideoRenderers(
        context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector, enableDecoderFallback: Boolean,
        eventHandler: Handler, eventListener: VideoRendererEventListener, allowedVideoJoiningTimeMs: Long, out: ArrayList<Renderer>,
    ) {
        super.buildVideoRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs, out)
        val i = out.indexOfFirst { it is MediaCodecVideoRenderer }
        if (i < 0) return
        val adapters = codecAdapterFactory
        out[i] = object : MediaCodecVideoRenderer(context, adapters, mediaCodecSelector, allowedVideoJoiningTimeMs,
            enableDecoderFallback, eventHandler, eventListener, MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY) {
            override fun codecNeedsSetOutputSurfaceWorkaround(name: String): Boolean = true
        }
    }
}
