package online.ghostnode.tvlauncher

import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.service.dreams.DreamService
import android.text.format.DateFormat
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import java.io.File
import java.util.Date
import kotlin.concurrent.thread

/**
 * Screensaver that plays the user's own videos (a folder on the TV, a USB drive,
 * or random Jellyfin videos), muted, shuffled, looping, with an optional clock.
 */
@OptIn(UnstableApi::class)
class VideoDream : DreamService() {
    private var player: ExoPlayer? = null
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var clock: TextView

    private val tick = object : Runnable {
        override fun run() {
            clock.text = DateFormat.getTimeFormat(this@VideoDream).format(Date())
            ui.postDelayed(this, 15_000)
        }
    }

    /** Every 2 minutes the text fades over to another corner, never quite the same spot: nothing burns in. */
    private var corner = Gravity.BOTTOM or Gravity.END
    private val move = object : Runnable {
        override fun run() {
            clock.animate().alpha(0f).setDuration(1200).withEndAction {
                corner = CORNERS.filter { it != corner }.random()
                clock.layoutParams = place()
                clock.animate().alpha(1f).setDuration(1200).start()
            }.start()
            ui.postDelayed(this, MOVE_MS)
        }
    }

    private fun place(): FrameLayout.LayoutParams {
        val x = (48..144).random(); val y = (36..108).random()
        return FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, corner).apply { setMargins(x, y, x, y) }
    }

    private companion object {
        const val MOVE_MS = 2L * 60 * 1000
        val CORNERS = listOf(Gravity.TOP or Gravity.START, Gravity.TOP or Gravity.END, Gravity.BOTTOM or Gravity.START, Gravity.BOTTOM or Gravity.END)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = true
        val prefs = Prefs(this)

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val p = ExoPlayer.Builder(this).build().apply {
            volume = 0f
            repeatMode = Player.REPEAT_MODE_ALL
            shuffleModeEnabled = true
            videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
        }
        player = p
        root.addView(PlayerView(this).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            player = p
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        clock = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 42f; setShadowLayer(12f, 0f, 2f, Color.BLACK)
            visibility = if (prefs.saverClock) TextView.VISIBLE else TextView.GONE
        }
        root.addView(clock, place())
        setContentView(root)

        thread {
            val uris = sources(prefs)
            ui.post {
                if (uris.isEmpty()) { clock.visibility = TextView.VISIBLE; clock.text = "Add videos in Ghost TV → Settings → Screensaver"; return@post }
                p.setMediaItems(uris.map { MediaItem.fromUri(it) })
                p.prepare(); p.play()
            }
        }
    }

    private fun sources(prefs: Prefs): List<Uri> {
        val out = ArrayList<Uri>()
        val exts = setOf("mp4", "mkv", "webm", "mov", "m4v", "ts")
        val dirs = listOf(File(prefs.saverFolder)) + (File("/storage").listFiles()?.filter { it.name != "emulated" && it.name != "self" } ?: emptyList())
        for (d in dirs) {
            val base = if (d.path.startsWith("/storage/") && d.path != prefs.saverFolder) File(d, "GhostSaver") else d
            base.walkTopDown().maxDepth(3).filter { it.isFile && it.extension.lowercase() in exts }.forEach { out.add(Uri.fromFile(it)) }
        }
        if (prefs.saverUseJellyfin) {
            val jf = Jellyfin(prefs)
            if (jf.signedIn) jf.randomVideos(20).forEach { out.add(Uri.parse(jf.directStreamUrl(it.id))) }
        }
        return out.shuffled()
    }

    override fun onDreamingStarted() { super.onDreamingStarted(); ui.post(tick); ui.postDelayed(move, MOVE_MS) }

    override fun onDreamingStopped() {
        ui.removeCallbacks(tick); ui.removeCallbacks(move)
        player?.pause()
        super.onDreamingStopped()
    }

    override fun onDetachedFromWindow() {
        player?.release(); player = null
        super.onDetachedFromWindow()
    }
}
