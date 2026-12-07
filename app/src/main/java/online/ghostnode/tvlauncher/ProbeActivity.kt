package online.ghostnode.tvlauncher

import android.app.Activity
import android.graphics.Color
import android.graphics.Rect
import android.media.tv.TvContract
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager
import android.media.tv.TvView
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

/**
 * Hidden test screen (adb only, through the AGENT broadcast's "probe" extra): what this
 * TV can show at once. HDMI inputs in TvViews (the hardware video plane, not decoded),
 * the local test clip in ExoPlayer (a decoder), in different arrangements. Everything
 * it finds goes to logcat (tag GhostProbe). It closes itself after "secs".
 *
 * Modes: info, hdmi1, hdmi2, hdmi3, hdmiclip, clip2, move, switch, quad.
 */
class ProbeActivity : Activity() {
    companion object { private const val TAG = "GhostProbe" }

    private lateinit var root: FrameLayout
    private val t0 = SystemClock.elapsedRealtime()
    private val players = ArrayList<ExoPlayer>()
    private val views = ArrayList<TvView>()

    private fun log(s: String) = Log.i(TAG, "+${SystemClock.elapsedRealtime() - t0}ms $s")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        root = FrameLayout(this).apply { setBackgroundColor(Color.rgb(20, 22, 28)) }
        setContentView(root)
        val mode = intent.getStringExtra("mode") ?: "info"
        val secs = intent.getIntExtra("secs", 25)
        log("mode=$mode secs=$secs")
        val hdmi = inputs()
        val W = 1920; val H = 1080
        fun r(l: Int, t: Int, w: Int, h: Int) = Rect(l, t, l + w, t + h)
        when (mode) {
            "info" -> {}
            "hdmi1" -> hdmi.getOrNull(0)?.let { tv(it, r(320, 180, 1280, 720), "A") }
            "hdmi2" -> { hdmi.getOrNull(0)?.let { tv(it, r(20, 290, 930, 523), "A") }; hdmi.getOrNull(1)?.let { tv(it, r(970, 290, 930, 523), "B") } }
            "hdmi3" -> hdmi.take(3).forEachIndexed { i, info -> tv(info, r(20 + i * 633, 360, 613, 345), "ABC"[i].toString()) }
            "hdmiclip" -> { hdmi.getOrNull(0)?.let { tv(it, r(20, 290, 930, 523), "A") }; clip(r(970, 290, 930, 523), "clip") }
            "hdmitex" -> { hdmi.getOrNull(0)?.let { tv(it, r(20, 290, 930, 523), "A") }; clip(r(970, 290, 930, 523), "tex", texture = true) }
            "tex2" -> { clip(r(20, 290, 930, 523), "tex1", texture = true); clip(r(970, 290, 930, 523), "tex2", texture = true) }
            "tex4" -> { hdmi.getOrNull(0)?.let { tv(it, r(0, 0, W / 2, H / 2), "A") }
                clip(r(W / 2, 0, W / 2, H / 2), "tex1", texture = true); clip(r(0, H / 2, W / 2, H / 2), "tex2", texture = true)
                clip(r(W / 2, H / 2, W / 2, H / 2), "tex3", texture = true) }
            "clip2" -> { clip(r(20, 290, 930, 523), "clip1"); clip(r(970, 290, 930, 523), "clip2") }
            "quad" -> {
                hdmi.getOrNull(0)?.let { tv(it, r(0, 0, W / 2, H / 2), "A") }
                hdmi.getOrNull(1)?.let { tv(it, r(W / 2, 0, W / 2, H / 2), "B") }
                clip(r(0, H / 2, W / 2, H / 2), "clip")
                label(r(W / 2, H / 2, W / 2, H / 2), "Android UI pane (graphics plane)")
            }
            "move" -> hdmi.getOrNull(0)?.let { info -> val v = tv(info, r(0, 0, W, H), "A"); animate(v) }
            "switch" -> hdmi.getOrNull(0)?.let { a ->
                val v = tv(a, r(320, 180, 1280, 720), "A")
                hdmi.getOrNull(1)?.let { b ->
                    root.postDelayed({ log("retune A -> ${b.id}"); v.tune(b.id, TvContract.buildChannelUriForPassthroughInput(b.id)) }, 8000)
                    root.postDelayed({ log("retune -> ${a.id}"); v.tune(a.id, TvContract.buildChannelUriForPassthroughInput(a.id)) }, 16000)
                }
            }
        }
        root.postDelayed({ log("done"); finish() }, secs * 1000L)
    }

    private fun inputs(): List<TvInputInfo> {
        val tim = getSystemService(TvInputManager::class.java)
        val all = tim?.tvInputList.orEmpty()
        for (i in all) {
            log("input ${i.id} type=${i.type} label=${i.loadLabel(this)} passthrough=${i.isPassthroughInput} hidden=${i.isHidden(this)} " +
                "tuners=${i.tunerCount} record=${i.canRecord()} parent=${i.parentId} state=${runCatching { tim!!.getInputState(i.id) }.getOrNull()}")
        }
        return all.filter { it.type == TvInputInfo.TYPE_HDMI }.sortedBy { it.id }
    }

    private fun label(at: Rect, text: String): TextView = TextView(this).apply {
        setTextColor(Color.WHITE); textSize = 14f; setBackgroundColor(Color.argb(150, 0, 0, 0)); setPadding(12, 6, 12, 6)
        this.text = text
    }.also { root.addView(it, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = at.left + 8; topMargin = at.top + 8 }) }

    private fun frame(at: Rect) = View(this).apply { setBackgroundColor(Color.argb(255, 60, 60, 70)) }.also {
        root.addView(it, FrameLayout.LayoutParams(at.width() + 4, at.height() + 4).apply { leftMargin = at.left - 2; topMargin = at.top - 2 })
    }

    private fun tv(info: TvInputInfo, at: Rect, name: String): TvView {
        frame(at)
        val v = TvView(this)
        root.addView(v, FrameLayout.LayoutParams(at.width(), at.height()).apply { leftMargin = at.left; topMargin = at.top })
        val tag = label(at, "$name ${info.loadLabel(this)} (${info.id.substringAfterLast('/')}): tuning")
        val start = SystemClock.elapsedRealtime()
        v.setCallback(object : TvView.TvInputCallback() {
            fun st(s: String) { log("$name ${info.id}: $s"); tag.text = "$name ${info.loadLabel(this@ProbeActivity)}: $s" }
            override fun onConnectionFailed(inputId: String) = st("connection failed")
            override fun onDisconnected(inputId: String) = st("disconnected")
            override fun onVideoAvailable(inputId: String) = st("video available after ${SystemClock.elapsedRealtime() - start}ms")
            override fun onVideoUnavailable(inputId: String, reason: Int) = st("video unavailable reason=$reason")
            override fun onVideoSizeChanged(inputId: String, width: Int, height: Int) = st("video ${width}x$height")
            override fun onTracksChanged(inputId: String, tracks: MutableList<android.media.tv.TvTrackInfo>?) =
                st("tracks ${tracks?.joinToString { t -> if (t.type == android.media.tv.TvTrackInfo.TYPE_VIDEO) "video:${t.id}:${t.videoWidth}x${t.videoHeight}@${t.videoFrameRate}" else "${t.type}:${t.id}:${t.language}" }}")
            override fun onContentBlocked(inputId: String, rating: android.media.tv.TvContentRating) = st("blocked $rating")
            override fun onTimeShiftStatusChanged(inputId: String, status: Int) = st("timeshift $status")
        })
        try { v.tune(info.id, TvContract.buildChannelUriForPassthroughInput(info.id)); log("$name tune ${info.id} sent") }
        catch (t: Throwable) { log("$name tune ${info.id} threw $t") }
        views.add(v)
        return v
    }

    private fun clip(at: Rect, name: String, texture: Boolean = false) {
        frame(at)
        val sv: View = if (texture) android.view.TextureView(this) else SurfaceView(this)
        root.addView(sv, FrameLayout.LayoutParams(at.width(), at.height()).apply { leftMargin = at.left; topMargin = at.top })
        val tag = label(at, "$name: starting")
        val f = java.io.File(getExternalFilesDir(null), "clip.mp4")
        val p = ExoPlayer.Builder(this).build()
        players.add(p)
        if (sv is SurfaceView) p.setVideoSurfaceView(sv) else p.setVideoTextureView(sv as android.view.TextureView)
        p.volume = 0f; p.repeatMode = Player.REPEAT_MODE_ONE
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(s: Int) { log("$name state=$s"); tag.text = "$name: state $s" }
            override fun onRenderedFirstFrame() { log("$name first frame"); tag.text = "$name: playing (decoder)" }
            override fun onPlayerError(e: androidx.media3.common.PlaybackException) { log("$name error ${e.errorCodeName} ${e.cause}"); tag.text = "$name: ERROR ${e.errorCodeName}" }
        })
        p.setMediaItem(MediaItem.fromUri(Uri.fromFile(f))); p.prepare(); p.play()
    }

    /** Moves and resizes a live HDMI view: first by transform (scale/translate), then by relayout. */
    private fun animate(v: TvView) {
        val start = SystemClock.elapsedRealtime() + 5000
        val tick = object : Runnable {
            override fun run() {
                val t = (SystemClock.elapsedRealtime() - start) / 1000f
                if (t < 0) { root.postDelayed(this, 100); return }
                if (t < 6f) {
                    // Phase 1: transform only.
                    val k = 0.5f + 0.25f * kotlin.math.cos(t * 1.5f)
                    v.pivotX = 0f; v.pivotY = 0f; v.scaleX = k; v.scaleY = k
                    v.translationX = (1920 * (1 - k)) * (0.5f + 0.5f * kotlin.math.sin(t)); v.translationY = 100f
                    if (t < 0.05f) log("phase transform")
                } else if (t < 12f) {
                    if (v.scaleX != 1f) { log("phase relayout"); v.scaleX = 1f; v.scaleY = 1f; v.translationX = 0f; v.translationY = 0f }
                    val k = 0.5f + 0.25f * kotlin.math.cos((t - 6) * 1.5f)
                    val lp = v.layoutParams as FrameLayout.LayoutParams
                    lp.width = (1920 * k).toInt(); lp.height = (1080 * k).toInt()
                    lp.leftMargin = ((1920 - lp.width) * (0.5f + 0.5f * kotlin.math.sin(t))).toInt(); lp.topMargin = 100
                    v.layoutParams = lp
                } else { log("phase end"); return }
                root.postOnAnimation(this)
            }
        }
        root.post(tick)
    }

    override fun onDestroy() {
        views.forEach { runCatching { it.reset() } }
        players.forEach { it.release() }
        super.onDestroy()
    }
}
