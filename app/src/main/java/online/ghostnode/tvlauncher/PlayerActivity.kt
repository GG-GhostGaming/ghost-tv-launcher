package online.ghostnode.tvlauncher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.util.UUID
import kotlin.concurrent.thread

/**
 * Built-in Jellyfin player. Direct play first (the TV's hardware decoders handle
 * most files); on a decoder/format error it falls back to a server HLS transcode.
 * Resumes from the saved position and reports progress back to Jellyfin.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : Activity() {
    companion object {
        private const val TAG = "GhostPlayer"
        fun start(ctx: Context, itemId: String, startTicks: Long) {
            ctx.startActivity(Intent(ctx, PlayerActivity::class.java)
                .putExtra("id", itemId).putExtra("start", startTicks)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private lateinit var player: ExoPlayer
    private lateinit var jf: Jellyfin
    private lateinit var itemId: String
    private val session = UUID.randomUUID().toString().replace("-", "")
    private var method = "DirectPlay"
    private var triedHls = false
    private val ui = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            val pos = player.currentPosition * 10_000
            val paused = !player.isPlaying
            thread { jf.reportProgress(itemId, pos, paused, session) }
            ui.postDelayed(this, 10_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        jf = Jellyfin(Prefs(this))
        itemId = intent.getStringExtra("id") ?: return finish()
        val startMs = intent.getLongExtra("start", 0) / 10_000

        val renderers = DefaultRenderersFactory(this)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
            .setEnableDecoderFallback(true)
        player = ExoPlayer.Builder(this, renderers).build()
        val view = PlayerView(this).apply {
            this.player = this@PlayerActivity.player
            keepScreenOn = true
            setShowSubtitleButton(true)
            controllerShowTimeoutMs = 3500
        }
        setContentView(view)
        view.requestFocus()

        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                Log.w(TAG, "playback error ${error.errorCodeName}", error)
                if (!triedHls) {
                    triedHls = true; method = "Transcode"
                    val pos = player.currentPosition
                    player.setMediaItem(MediaItem.fromUri(Uri.parse(jf.hlsUrl(itemId, session))), pos)
                    player.prepare(); player.play()
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) finish()
            }
        })

        player.setMediaItem(MediaItem.fromUri(Uri.parse(jf.directStreamUrl(itemId))), startMs)
        player.prepare()
        player.playWhenReady = true
        thread { jf.reportStart(itemId, startMs * 10_000, method, session) }
        ui.postDelayed(ticker, 10_000)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Media keys on the remote
        if (event.action == KeyEvent.ACTION_DOWN) when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { player.playWhenReady = !player.playWhenReady; return true }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { player.seekTo(player.currentPosition + 30_000); return true }
            KeyEvent.KEYCODE_MEDIA_REWIND -> { player.seekTo((player.currentPosition - 10_000).coerceAtLeast(0)); return true }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onPause() {
        super.onPause()
        player.pause()
    }

    override fun onDestroy() {
        ui.removeCallbacks(ticker)
        val pos = player.currentPosition * 10_000
        thread { jf.reportStopped(itemId, pos, session) }
        player.release()
        super.onDestroy()
    }
}
