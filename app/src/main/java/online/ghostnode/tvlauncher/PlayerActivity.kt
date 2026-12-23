package online.ghostnode.tvlauncher

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.ForwardingPlayer
import androidx.media3.session.MediaSession
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import online.ghostnode.tvlauncher.ui.GhostTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.concurrent.thread

/**
 * Built-in Jellyfin player. Direct play first (the TV's hardware decoders, video
 * on its own 4K plane); on a format error it falls back to a server HLS
 * transcode. Resumes, reports progress, and uses controls laid out like the
 * Jellyfin web player.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {
    companion object {
        private const val TAG = "GhostPlayer"
        /** The open player, if any (for the key service: see [castCameUp]). */
        var current: PlayerActivity? = null; private set
        val JF_BLUE = Color(0xFF00A4DC) // Jellyfin web accent
        /** The full-screen player that's still open behind something, or null. */
        private fun open() = current?.takeIf { it.pane == null && it.pipInput == null && !it.isFinishing && !it.isDestroyed }

        /** Back to the open player, playing on from where it was. False when there is none. */
        fun resume(): Boolean {
            val p = open() ?: return false
            Log.i(TAG, "back to the open player at ${p.player.currentPosition}ms")
            p.runOnUiThread { p.comeBack() }
            return true
        }

        /** [fromStart]: "play from the beginning" was asked for, even if it's already open. */
        fun start(ctx: Context, itemId: String, startTicks: Long, fromStart: Boolean = false) {
            // From a Home pane in Multiview: plays in that pane.
            if (PanePlay.handler?.invoke(PanePlay.Req(itemId, startTicks)) == true) return
            // Already open: the same player goes on, never a second one of the same thing.
            open()?.takeIf { it.itemId == itemId }?.let { p -> if (fromStart) p.player.seekTo(0); resume(); return }
            stopAll()
            // Its own full-screen task, never an old one (a player left in a Multiview pane
            // window came back there, small, with what it had played).
            val opts = android.app.ActivityOptions.makeBasic().toBundle().apply { putInt("android.activity.windowingMode", 1) }
            ctx.startActivity(Intent(ctx, PlayerActivity::class.java)
                .putExtra("id", itemId).putExtra("start", startTicks)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK), opts)
        }
        /** A YouTube video, through the YouTube plugin, in this same player (full screen). */
        /** YouTube Shorts: [list] (Shorts, as the plugin gives them) from [at]; Up/Down move through them. */
        fun startShorts(ctx: Context, list: List<org.json.JSONObject>, at: Int) {
            val v = list.getOrNull(at) ?: return
            stopAll()
            val opts = android.app.ActivityOptions.makeBasic().toBundle().apply { putInt("android.activity.windowingMode", 1) }
            ctx.startActivity(Intent(ctx, PlayerActivity::class.java)
                .putExtra("yt", v.optString("id")).putExtra("yt_shorts", org.json.JSONArray(list).toString()).putExtra("yt_shorts_at", at)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK), opts)
        }
        fun startYouTube(ctx: Context, videoId: String, startMs: Long = 0) {
            open()?.takeIf { it.itemId == "yt:$videoId" && !it.shortsMode }?.let { p -> if (startMs > 0) p.player.seekTo(startMs); resume(); return }
            stopAll()
            val opts = android.app.ActivityOptions.makeBasic().toBundle().apply { putInt("android.activity.windowingMode", 1) }
            ctx.startActivity(Intent(ctx, PlayerActivity::class.java)
                .putExtra("yt", videoId).putExtra("yt_start", startMs)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK), opts)
        }
        /**
         * The same player inside a Multiview pane: [pane] = left, top, right, bottom as
         * fractions of the screen. The whole player screen is laid out as on a full screen
         * and drawn smaller there, over Multiview (which keeps showing around it).
         */
        fun startInPane(ctx: Context, r: PanePlay.Req, pane: FloatArray) {
            // Its own task (MULTIPLE_TASK: not Home's, which has the same affinity), as a window
            // exactly over the pane, like an app pane. It used to open in Multiview's own task,
            // over it: bringing Multiview back (its button) then closed it.
            stopAll()
            val dm = ctx.resources.displayMetrics
            val b = android.graphics.Rect((pane[0] * dm.widthPixels).toInt(), (pane[1] * dm.heightPixels).toInt(),
                (pane[2] * dm.widthPixels).toInt(), (pane[3] * dm.heightPixels).toInt())
            val opts = android.app.ActivityOptions.makeBasic().setLaunchBounds(b).toBundle()
                .apply { putInt("android.activity.windowingMode", 5) }
            ctx.startActivity(Intent(ctx, PlayerActivity::class.java)
                .putExtra("id", r.id).putExtra("start", r.startTicks).putExtra("pane", pane)
                .apply { r.testUrl?.let { putExtra("test_url", it) } }
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK), opts)
        }
        /** Players open in Multiview panes (the pane shows Home again when none is left). */
        private val livePane = java.util.concurrent.atomic.AtomicInteger(0)
        /** Home pressed: a player in a pane goes with Multiview. */
        fun closePane() { for (p in live.toList()) if (p.pane != null) p.stopNow() }
        /**
         * One player at a time (one decoder: two overlapping have reset this TV). Cameras will be
         * the one exception, with their own player.
         */
        private val live = mutableListOf<PlayerActivity>()
        /** YouTube Music is starting: a full-screen player stops (Multiview panes keep playing). */
        fun stopForMusic() { for (p in live.toList()) if (p.pane == null) p.stopNow() }
        /** Every player stops now and goes: before another opens, or a mode changes. */
        fun stopAll() { for (p in live.toList()) p.stopNow() }
    }

    // ---- Picture in picture (TV mode only, see Pip) -------------------------------------------
    /** The HDMI input shown full screen under the video, or null (not in picture in picture). */
    private var pipInput by mutableStateOf<String?>(null)
    private var pipCorner by mutableIntStateOf(2)
    /** The mini player's controls show until then (and whenever it's paused). */
    private var pipHudUntil by mutableLongStateOf(0L)
    /** Inputs to choose from (more than one is on), or null. */
    private var pipChoices by mutableStateOf<List<Pip.Input>?>(null)
    /** The mini player's sound menu is open; its row (0 video, 1 HDMI, 2 corner). */
    private var pipMenu by mutableStateOf(false)
    private var pipRow by mutableIntStateOf(0)
    /** The sound mix (Prefs keeps it): levels 0-100 and mutes, video and HDMI. */
    private var vidVol by mutableIntStateOf(100)
    private var hdmiVol by mutableIntStateOf(100)
    private var vidMute by mutableStateOf(false)
    private var hdmiMute by mutableStateOf(false)
    /** The TvView playing the HDMI input (its sound level). */
    private var pipTv: android.media.tv.TvView? = null

    /**
     * The mix, each source at its own level (a share of [tvVolBase], the TV volume the remote set).
     * TCL's HDMI input has no level, only on/off (setStreamVolume takes 0 or 1), and its sound is
     * mixed in hardware at the TV's own volume: so the TV's volume is set to HDMI's level. The video
     * is then set against it on the TV's own volume curve (dB per step): turned down in the player,
     * or turned up past it with a LoudnessEnhancer on its audio session (up to [MAX_BOOST_DB]).
     * HDMI muted or at 0: the TV's volume is the video's. The TV's volume comes back in [restoreTvVol].
     */
    private val audio by lazy { getSystemService(AUDIO_SERVICE) as android.media.AudioManager }
    private var tvVolBase = -1
    private var tvVolSet = -1
    private var boost: android.media.audiofx.LoudnessEnhancer? = null
    private val MAX_BOOST_DB = 30f
    private fun hdmiLevel() = if (hdmiMute) 0 else hdmiVol
    private fun vidLevel() = if (vidMute) 0 else vidVol
    /** The level the TV's volume follows: HDMI's, or the video's when HDMI is off. */
    private fun anchorLevel() = hdmiLevel().takeIf { it > 0 } ?: vidLevel()
    private fun stepOf(level: Int) = if (level <= 0 || tvVolBase <= 0) 0 else maxOf(1, Math.round(tvVolBase * level / 100f))
    /** The remote's volume keys moved the TV's volume since our last set: that's the new base. */
    private fun syncTvVolBase() {
        if (tvVolBase < 0 || tvVolSet < 0) return
        val cur = runCatching { audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) }.getOrNull() ?: return
        if (cur == tvVolSet) return
        val a = anchorLevel()
        val max = audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
        tvVolBase = if (a > 0) (cur * 100 / a).coerceAtMost(max) else cur
        tvVolSet = cur
    }
    private fun restoreTvVol() {
        boost?.let { runCatching { it.enabled = false; it.release() } }; boost = null
        if (tvVolBase < 0) return
        syncTvVolBase()
        runCatching { VolumePanel.quiet(); audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, tvVolBase, 0) }
        Log.i(TAG, "pip: TV volume back to $tvVolBase")
        tvVolBase = -1; tvVolSet = -1
    }
    /** dB of a TV volume step on the speaker's curve (linear steps if the TV won't say). */
    private fun stepDb(step: Int): Float {
        if (step <= 0) return Float.NEGATIVE_INFINITY
        val db = runCatching { audio.getStreamVolumeDb(android.media.AudioManager.STREAM_MUSIC, step, android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) }.getOrNull()
        return if (db != null && db.isFinite()) db else 20f * kotlin.math.log10(step.toFloat() / maxOf(1, audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)))
    }
    /** The video's level against the TV's volume: under it in the player, over it boosted. */
    private fun setVideoGain(db: Float) {
        if (db == Float.NEGATIVE_INFINITY) { player.volume = 0f; boost?.enabled = false; return }
        if (db <= 0f) { player.volume = Math.pow(10.0, db / 20.0).toFloat(); boost?.enabled = false; return }
        player.volume = 1f
        val b = boost ?: runCatching { android.media.audiofx.LoudnessEnhancer(player.audioSessionId) }.onFailure { Log.w(TAG, "pip: no boost: $it") }.getOrNull()?.also { boost = it }
        if (b != null) runCatching { b.setTargetGain(Math.round(db.coerceAtMost(MAX_BOOST_DB) * 100)); b.enabled = true }
    }
    private fun hdmiOn() = if (hdmiLevel() == 0) 0f else 1f
    private fun applyMix() {
        val h = hdmiLevel(); val v = vidLevel()
        if (tvVolBase >= 0 && !audio.isVolumeFixed) {
            syncTvVolBase()
            val idx = if (anchorLevel() > 0) stepOf(anchorLevel()) else tvVolBase
            runCatching { VolumePanel.quiet(); audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, idx, 0) }
            tvVolSet = idx
            val db = when {
                v == 0 -> Float.NEGATIVE_INFINITY
                h == 0 -> 0f
                else -> stepDb(stepOf(v)) - stepDb(idx)
            }
            setVideoGain(db)
            Log.i(TAG, "pip mix: base $tvVolBase, TV $idx, HDMI $h, video $v (${"%.1f".format(db)} dB)")
        } else player.volume = v / 100f
        runCatching { pipTv?.setStreamVolume(hdmiOn()) }
        settings.pipVideoVol = vidVol; settings.pipHdmiVol = hdmiVol; settings.pipVideoMute = vidMute; settings.pipHdmiMute = hdmiMute
    }
    /** Closing without handing the TV to the HDMI input (Multiview started, another player). */
    private var quietEnd = false

    private fun pipHud(ms: Long = 4000) { pipHudUntil = System.currentTimeMillis() + ms }

    private fun pipAllowed() = pane == null && settings.pipPlayer && !MultiViewActivity.running && MultiViewActivity.instance == null

    private fun askPip() {
        if (!pipAllowed()) return
        val ins = Pip.inputs(this).filter { it.on }
        when {
            ins.isEmpty() -> online.ghostnode.tvlauncher.core.Notify.toast("Nothing is on at an HDMI input")
            ins.size == 1 -> enterPip(ins[0].id)
            else -> { osd = false; pipChoices = ins.sortedByDescending { it.id == settings.pipInput } }
        }
    }

    private fun enterPip(id: String) {
        // TV mode only: never in Multiview (a pane player, or any player while Multiview is open).
        if (!pipAllowed()) return
        Log.i(TAG, "picture in picture over $id")
        osd = false; pipChoices = null
        settings.pipInput = id; pipCorner = settings.pipCorner.coerceIn(0, 3)
        // See-through: HDMI is on the hardware video plane under every window; the video goes
        // to a TextureView (PipScreen), the plane is HDMI's.
        window.setFormat(android.graphics.PixelFormat.TRANSLUCENT)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        HdmiWindow.full()
        pipHud(7000)
        vidVol = settings.pipVideoVol.coerceIn(0, 100); hdmiVol = settings.pipHdmiVol.coerceIn(0, 100)
        vidMute = settings.pipVideoMute; hdmiMute = settings.pipHdmiMute
        pipMenu = false; pipRow = 0
        tvVolBase = runCatching { audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) }.getOrDefault(-1); tvVolSet = -1
        applyMix()
        pipInput = id
    }

    /** Back to the full-screen player (HDMI closes). */
    private fun leavePip() {
        if (pipInput == null) return
        Log.i(TAG, "picture in picture: full screen again")
        pipInput = null; pipMenu = false; pipTv = null
        restoreTvVol()
        player.volume = 1f
        HdmiWindow.colorRange(HdmiWindow.RANGE_AUTO)
        window.setFormat(android.graphics.PixelFormat.OPAQUE)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.BLACK))
        osd = true
    }

    /** Closed in picture in picture (Back, the video ended): the HDMI input stays, full screen in the TV's app. */
    override fun finish() {
        val id = pipInput
        restoreTvVol()
        if (id != null && !quietEnd) { HdmiWindow.colorRange(HdmiWindow.RANGE_AUTO); Pip.openFull(this, id) }
        super.finish()
    }

    /** Stops playing right away (lets go of the decoder) and closes. */
    private fun stopNow() {
        quietEnd = true
        live.remove(this)
        if (::player.isInitialized) runCatching { player.stop() }
        if (!isFinishing) finishAndRemoveTask()
    }

    /** Set: playing in a Multiview pane (see [startInPane]). */
    private var pane by mutableStateOf<FloatArray?>(null)

    /** Its Multiview pane moved or changed size (another layout, full screen): drawn to fit it again. The window itself is moved by Multiview. */
    fun paneMoved(p: FloatArray) { if (pane != null && !p.contentEquals(pane)) pane = p }
    val inPane get() = pane != null

    private lateinit var player: ExoPlayer
    // Published to the system (media_session): Google Home / Cast's now playing,
    // the Ghost TV quick panel, Home Assistant's Android TV integrations.
    private var mediaSession: MediaSession? = null
    private var meta: MediaMetadata = MediaMetadata.EMPTY
    private var prevEpisode: Jellyfin.Item? = null
    private lateinit var jf: Jellyfin
    // The item playing; changes in place when the next episode starts (one player,
    // one decoder: a second player overlapping the first has reset this TV).
    private var itemId by mutableStateOf("")
    private var session = UUID.randomUUID().toString().replace("-", "")
    private var method = "DirectPlay"
    private var triedHls = false

    // OSD state shared with key handling
    private var osd by mutableStateOf(true)
    private var lastInput by mutableLongStateOf(System.currentTimeMillis())
    private var seekFlash by mutableStateOf<String?>(null)
    /** When it was last set: every press restarts its 0.9 s (keyed on the text, a second "+30s" landing
     *  as the first was cleared looked unchanged, so nothing cleared it again and it stayed up). */
    private var seekFlashAt by mutableLongStateOf(0L)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // One player: any other stops before this one takes the decoder.
        for (p in live.toList()) if (p !== this) p.stopNow()
        live += this
        current = this
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        pane = intent.getFloatArrayExtra("pane")?.takeIf { it.size == 4 }
        // (In a pane its window is the pane: startInPane.)
        if (pane != null) livePane.incrementAndGet()
        // One thing playing at a time: YouTube Music closes (not in Multiview, where panes share the screen).
        if (pane == null) MusicSession.close()
        val prefs = Prefs(this)
        jf = Jellyfin(prefs)
        // Test clip (from the adb-only AGENT broadcast): a local file, nothing reported to Jellyfin.
        testUrl = intent.getStringExtra("test_url")
        // A YouTube video (YouTube plugin): nothing reported to Jellyfin either.
        ytId = intent.getStringExtra("yt")
        intent.getStringExtra("yt_shorts")?.let { s -> runCatching {
            val a = org.json.JSONArray(s); for (k in 0 until a.length()) a.optJSONObject(k)?.let { shorts.add(it) }
            shortsAt = intent.getIntExtra("yt_shorts_at", 0).coerceIn(0, (shorts.size - 1).coerceAtLeast(0))
        } }
        // Shorts open on the Short itself, like the app; OK brings up the controls.
        if (shorts.isNotEmpty()) osd = false
        itemId = when {
            testUrl != null -> "test"
            ytId != null -> "yt:$ytId"
            else -> intent.getStringExtra("id") ?: return finish()
        }
        val startMs = intent.getLongExtra("start", 0) / 10_000
        // (adb test hook: straight into picture in picture.)
        intent.getStringExtra("pip")?.let { want ->
            window.decorView.postDelayed({
                val ins = Pip.inputs(this).filter { it.on }
                (ins.firstOrNull { it.id == want } ?: ins.firstOrNull())?.let { enterPip(it.id) }
            }, 1500)
        }

        FreshCodecRenderers.load(this, plugin = !jfMode)
        player = ExoPlayer.Builder(this, FreshCodecRenderers(this)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
            .setEnableDecoderFallback(true))
            // Auth header for HLS (this server rejects ?api_key= there).
            .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
                androidx.media3.datasource.DefaultDataSource.Factory(this, androidx.media3.datasource.DefaultHttpDataSource.Factory()
                    .setDefaultRequestProperties(mapOf("Authorization" to jf.authHeader())))))
            .build()
        // (Tunneled playback was tried for upright 4K on build 185: the driver won't start it.)
        // This TV's chip shows video at most 4096x2176: a taller stream (upright 4K) decodes but its
        // picture can't be presented (measured build 185: "C2_VDEC: failed to update crop" every frame;
        // tunneled: decoder init failed). Upright 4K therefore plays at its next size, 1080x1920.
        // Since build 193 upright videos taller than that are told to the decoder on their side
        // (FreshCodecRenderers), which the chip shows; sizes that don't fit either way are left
        // out by the decoder's own capability check.
        if (!FreshCodecRenderers.rotatedHw) player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setMaxVideoSize(FreshCodecRenderers.MAX_W, FreshCodecRenderers.MAX_H).build()
        Log.i(TAG, "start item=$itemId at ${startMs}ms")
        // Diagnostics: what the decoder is doing, and any stall long enough to look like a freeze.
        var bufferingSince = 0L
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                val name = when (state) { Player.STATE_IDLE -> "idle"; Player.STATE_BUFFERING -> "buffering"; Player.STATE_READY -> "ready"; else -> "ended" }
                if (state == Player.STATE_BUFFERING) bufferingSince = android.os.SystemClock.elapsedRealtime()
                else if (bufferingSince != 0L) {
                    val ms = android.os.SystemClock.elapsedRealtime() - bufferingSince; bufferingSince = 0
                    if (ms > 3000) Log.w(TAG, "STALL ${ms}ms at pos=${player.currentPosition} buffered=${player.bufferedPosition} method=$method")
                }
                Log.i(TAG, "state=$name pos=${player.currentPosition} buffered=${player.bufferedPosition}")
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { Log.i(TAG, "playing=$isPlaying pos=${player.currentPosition}") }
            override fun onVideoSizeChanged(v: androidx.media3.common.VideoSize) {
                // Upright 4K told to the decoder as landscape (FreshCodecRenderers): the driver then
                // reports the landscape size and the picture came out stretched (build 190, seen on
                // the TV). The stream's real shape decides the picture's shape instead.
                setShape(player.videoFormat)
                Log.i(TAG, "video ${v.width}x${v.height}${trueAspect?.let { " (shown at the stream's own shape ${"%.3f".format(it)})" } ?: ""}")
                portrait = v.height > v.width || trueAspect != null
            }
            // Sound and picture start together: playback waits for the first frame on screen.
            override fun onRenderedFirstFrame() {
                Log.i(TAG, "first frame on screen${if (preparedAt > 0) " ${android.os.SystemClock.elapsedRealtime() - preparedAt}ms after prepare" else ""}")
                releaseHold()
                shortFrame = true
            }
            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                // Nothing to wait for without a picture.
                if (holdForFrame && !tracks.isEmpty && !tracks.isTypeSelected(androidx.media3.common.C.TRACK_TYPE_VIDEO)) releaseHold()
                // Upright video (a Short, a phone video): its quality is counted by its width.
                val vf = tracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO }
                    .flatMap { g -> (0 until g.length).map { g.getTrackFormat(it) } }.filter { it.width > 0 && it.height > 0 }
                val up = vf.isNotEmpty() && vf.count { it.height > it.width } * 2 > vf.size
                if (up != uprightStream) { uprightStream = up; if (ytId != null) applyYtQuality(settings.ytQuality) }
            }
        })
        player.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onVideoDecoderInitialized(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, name: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                Log.i(TAG, "video decoder $name (${initializationDurationMs}ms)")
            }
            // Which stream it picked (codec, size, frame rate, bitrate): what lag reports are traced by.
            override fun onVideoInputFormatChanged(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, f: androidx.media3.common.Format, r: androidx.media3.exoplayer.DecoderReuseEvaluation?) {
                Log.i(TAG, "video stream ${f.sampleMimeType} ${f.codecs} ${f.width}x${f.height} ${f.frameRate}fps ${f.bitrate / 1000}kbps")
                setShape(f)
            }
            override fun onAudioDecoderInitialized(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, name: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                Log.i(TAG, "audio decoder $name format=${player.audioFormat?.sampleMimeType}")
            }
            override fun onDroppedVideoFrames(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
                if (droppedFrames >= 10) Log.w(TAG, "dropped $droppedFrames frames in ${elapsedMs}ms at pos=${player.currentPosition}")
            }
        })
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                Log.w(TAG, "playback error ${error.errorCodeName}", error)
                // The chip refused upright 4K (tried on hardware, see FreshCodecRenderers): never
                // again, and this video goes on from here at the next size down.
                // (The format isn't known by then: the decoder is set up for the largest size first.)
                if (FreshCodecRenderers.rotatedHw &&
                    error.errorCode in PlaybackException.ERROR_CODE_DECODER_INIT_FAILED..PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED) {
                    Log.w(TAG, "upright size refused by the hardware decoder: this player drops a size")
                    FreshCodecRenderers.refused(applicationContext)
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setMaxVideoSize(FreshCodecRenderers.MAX_W, FreshCodecRenderers.MAX_H).build()
                    val at = player.currentPosition
                    player.seekTo(at); holdUntilFrame(armNow = true); player.prepare(); return
                }
                if (ytId != null) {
                    // Once: ask as another YouTube client (403s and the like), from where it was.
                    if (!ytRetried && YouTubePlugin.has(applicationContext, "failed")) {
                        ytRetried = true; val id = ytId!!; val at = player.currentPosition; val c = applicationContext
                        thread { YouTubePlugin.failed(c, id); runOnUiThread { if (!isFinishing) loadYouTube(at) } }
                    } else ytFailed("YouTube video failed: ${error.errorCodeName}")
                    return
                }
                if (!triedHls) {
                    triedHls = true; method = "Transcode"
                    val pos = player.currentPosition
                    player.setMediaItem(mediaItem((jf.hlsUrl(itemId, session))), pos)
                    holdUntilFrame(armNow = true); player.prepare()
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state != Player.STATE_ENDED) return
                // YouTube: autoplay counts down to its next pick (not with repeat one, or the sleep
                // timer set to "end of this video"); otherwise the player closes as before.
                if (shortsMode) {
                    // A Short (as Morphe's "Autoplay Shorts", YouTube's own AUTO_ADVANCE): plays once and
                    // the next one starts; with a menu or panel open it repeats instead, like the app.
                    if (shortsAuto && repeat != 1 && sleepAtMs != -1L && !overlayUp) shortGo(1)
                    else if (sleepAtMs == -1L) finish() else { player.seekTo(0); player.play() }
                    return
                }
                if (ytId != null) {
                    if (ytAutoplay && ytNext != null && repeat != 1 && sleepAtMs != -1L) { ytEnded = true; osd = false; Log.i(TAG, "autoplay: up next ${ytNext?.optString("id")}") }
                    else finish()
                    return
                }
                // Episode over: the next one plays (Up Next counted down to this),
                // unless Up Next was hidden or the sleep timer is "end of this video".
                val next = nextEpisode
                if (next != null && !upNextHidden && sleepAtMs != -1L) switchTo(next) else finish()
            }
        })
        // Last used player settings (Settings cog), remembered across videos and updates.
        settings = prefs
        ytAutoplay = prefs.ytAutoplay; shortsAuto = prefs.ytShortsAuto
        if (shortsMode && shorts.size - shortsAt <= 3) loadMoreShorts()
        aspect = prefs.playerAspect; quality = prefs.playerQuality; repeat = prefs.playerRepeat; showInfo = prefs.playerInfo
        if (repeat == 1 || testUrl != null) player.repeatMode = Player.REPEAT_MODE_ONE
        player.setPlaybackSpeed(prefs.playerSpeed)
        if (ytId == null) player.setMediaItem(mediaItem((startUrl(itemId))), startMs)
        holdUntilFrame(armNow = false)
        // If a Home preview just let go of the video chip, give it 2 s before
        // starting the real decoder (see PreviewGate / watchdog,V1DSP).
        val wait = (2000 - (android.os.SystemClock.elapsedRealtime() - online.ghostnode.tvlauncher.ui.PreviewGate.releasedAt)).coerceIn(0, 2000)
        Log.i(TAG, "decoder start delay ${wait}ms")
        prepareAfter = android.os.SystemClock.elapsedRealtime() + wait
        if (prefs.googleHomeNowPlaying && jfMode && pane == null) startDecoy()
        // With the Cast session starting, the decoder starts once our player is back on top.
        else if (ytId != null) loadYouTube(intent.getLongExtra("yt_start", 0))
        else window.decorView.postDelayed({ prepareOnce() }, wait)
        if (jfMode) { val i = itemId; val m = method; val s = session; WatchReports.send { jf.reportStart(i, startMs * 10_000, m, s) } }

        // Media session: remote "next/previous" mean the next/previous episode.
        val sessionPlayer = object : ForwardingPlayer(player) {
            override fun getAvailableCommands(): Player.Commands = super.getAvailableCommands().buildUpon()
                .addAll(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, Player.COMMAND_STOP).build()
            override fun isCommandAvailable(command: Int) = availableCommands.contains(command)
            override fun seekToNext() { nextEpisode?.let { switchTo(it) } }
            override fun seekToNextMediaItem() = seekToNext()
            override fun seekToPrevious() { val p = prevEpisode; if (p == null || player.currentPosition > 5000) player.seekTo(0) else switchTo(p) }
            override fun seekToPreviousMediaItem() { prevEpisode?.let { switchTo(it) } }
            override fun stop() { player.pause(); finish() }
            // Play pressed while the player is behind Home (its card, a phone): the picture comes back too.
            override fun play() { if (behind) comeBack() else super.play() }
            override fun setPlayWhenReady(on: Boolean) { if (on && behind) comeBack() else super.setPlayWhenReady(on) }
        }
        mediaSession = runCatching {
            MediaSession.Builder(this, sessionPlayer).setId("ghost-tv-player")
                .setSessionActivity(android.app.PendingIntent.getActivity(this, 0,
                    // Through Home: an intent to this class would open a second, empty player.
                    online.ghostnode.tvlauncher.core.Open.homeIntent().putExtra("resume_player", true),
                    android.app.PendingIntent.FLAG_IMMUTABLE))
                .build()
        }.onFailure { Log.w(TAG, "media session", it) }.getOrNull()
        // Ours -> Google Home: play/pause and seeks go to the Cast session.
        player.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!holdForFrame) decoy?.sync(playWhenReady, player.currentPosition, seeked = false)
                if (!playWhenReady && decoyLost) scheduleRelaunch()
            }
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) decoy?.sync(player.playWhenReady, new.positionMs, seeked = true)
            }
        })

        accent = Color(prefs.playerAccent)
        setContent { GhostTheme(accent, prefs.uiScale / 100f) {
            val p = pane
            val pin = pipInput
            if (pin != null) PipScreen(pin)
            else if (p == null) Box(Modifier.fillMaxSize()) { PlayerScreen(); pipChoices?.let { PipChooser(it) } }
            else Box(Modifier.fillMaxSize()) {
                // Its window is the pane: laid out as on a full screen, drawn at the pane's size.
                Box(Modifier.fillMaxSize().clip(RoundedCornerShape(14.dp))) {
                    val d = androidx.compose.ui.platform.LocalDensity.current
                    val s = ((p[2] - p[0])).coerceIn(0.2f, 1f)
                    CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density * s, d.fontScale)) {
                        PlayerScreen()
                    }
                }
            }
        } }
    }

    // ---- Remote keys while the OSD is hidden (Jellyfin web behaviour) ----------
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        lastInput = System.currentTimeMillis()
        if (pipInput != null) return pipKey(event) || super.dispatchKeyEvent(event)
        if (pipChoices != null) return super.dispatchKeyEvent(event)
        // The info button: about what's playing, in a panel beside it. Up/Down scroll it.
        if (event.keyCode == KeyEvent.KEYCODE_INFO) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && !shortsMode) { about = !about; if (about) osd = false }
            return true
        }
        if (about) when (event.keyCode) {
            KeyEvent.KEYCODE_BACK -> { if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) about = false; return true }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (event.action == KeyEvent.ACTION_DOWN) aboutScroll += if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) 1 else -1
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) togglePlay(); return true }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> return true
        }
        // Held buttons repeat: play/pause, next and previous act once per press (holding
        // play/pause flipped it back and forth); fast forward and rewind keep going.
        val once = event.repeatCount == 0
        if (event.action == KeyEvent.ACTION_DOWN) when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { if (once) { togglePlay(); osd = true }; return true }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { holdForFrame = false; player.play(); return true }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { holdForFrame = false; player.pause(); osd = true; return true }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seekBy(30_000); return true }
            KeyEvent.KEYCODE_MEDIA_REWIND -> { seekBy(-10_000); return true }
            // Remote / Google Home remote next & previous: the next / previous episode.
            KeyEvent.KEYCODE_MEDIA_NEXT -> { if (once) nextEpisode?.let { switchTo(it) }; return true }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { if (once) { val p = prevEpisode; if (p == null || player.currentPosition > 5000) player.seekTo(0) else switchTo(p) }; return true }
        }
        // Shorts: Down = swipe up to the next Short, Up = back to the one before (controls hidden).
        if (shortsMode && !osd && !overlayUp && event.keyCode in setOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN)) {
            if (event.action == KeyEvent.ACTION_DOWN && once)
                shortGo(if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN || event.keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN) 1 else -1)
            return true
        }
        if ((upNextShown || skipShown || ytEnded) && !osd) return super.dispatchKeyEvent(event)
        if (!osd && event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { seekBy(-10_000); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { seekBy(30_000); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { if (once) { togglePlay(); osd = true }; return true }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> { osd = true; return true }
            }
        }
        if (!osd && event.action == KeyEvent.ACTION_UP && event.keyCode in setOf(
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN)) return true
        return super.dispatchKeyEvent(event)
    }

    /**
     * The mini player's remote: OK play/pause, Left/Right seek, Up full screen, Down the next
     * corner, Back closes it (HDMI stays). Any key shows its controls for a few seconds.
     */
    private fun pipKey(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN
        val first = down && e.repeatCount == 0
        // The sound menu: Up/Down a row, Left/Right the level, OK mute (or the next corner), Back closes it.
        if (pipMenu) {
            when (e.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> if (down) pipRow = (pipRow + 2) % 3
                KeyEvent.KEYCODE_DPAD_DOWN -> if (down) pipRow = (pipRow + 1) % 3
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) {
                    val d = if (e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -10 else 10
                    when (pipRow) {
                        0 -> { vidVol = (vidVol + d).coerceIn(0, 100); vidMute = false }
                        1 -> { hdmiVol = (hdmiVol + d).coerceIn(0, 100); hdmiMute = false }
                        else -> { pipCorner = (pipCorner + (if (d > 0) 1 else 3)) % 4; settings.pipCorner = pipCorner }
                    }
                    applyMix()
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> if (first) {
                    when (pipRow) {
                        0 -> vidMute = !vidMute
                        1 -> hdmiMute = !hdmiMute
                        else -> { pipCorner = (pipCorner + 1) % 4; settings.pipCorner = pipCorner }
                    }
                    applyMix()
                }
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_MENU -> { if (!down && !e.isCanceled) pipMenu = false; pipHud(); return true }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (first) togglePlay()
                else -> return false
            }
            pipHud()
            return true
        }
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { if (first) togglePlay() }
            KeyEvent.KEYCODE_MEDIA_PLAY -> if (first) { holdForFrame = false; player.play() }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> if (first) { holdForFrame = false; player.pause() }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> if (down) seekBy(-10_000)
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> if (down) seekBy(30_000)
            KeyEvent.KEYCODE_DPAD_UP -> { if (first) leavePip(); return true }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU -> if (first) { pipMenu = true; pipRow = 0 }
            KeyEvent.KEYCODE_BACK -> { if (!down && !e.isCanceled) finish(); return true }
            KeyEvent.KEYCODE_INFO -> {}
            else -> return false
        }
        pipHud()
        return true
    }

    /** The info panel is open; how far it's scrolled, in presses. */
    private var about by mutableStateOf(false)
    private var aboutScroll by mutableIntStateOf(0)

    private fun togglePlay() {
        // Pressed while waiting for the first frame: that's "pause", keep it paused.
        if (holdForFrame) { holdForFrame = false; return }
        if (player.isPlaying) player.pause() else player.play()
    }

    // ---- Start sound and picture together -------------------------------------------
    // With play-when-ready on, sound can start before the picture is on screen (the video
    // surface comes up late, e.g. while the Cast screen was briefly in front). Stay paused
    // until the first frame is drawn, then play; never wait longer than a few seconds.
    private var holdForFrame = false
    private var preparedAt = 0L
    private val frameTimeout = Runnable { if (holdForFrame) { Log.w(TAG, "no first frame yet, playing anyway"); releaseHold() } }
    private fun holdUntilFrame(armNow: Boolean) {
        holdForFrame = true; player.playWhenReady = false
        if (armNow) armFrameTimeout()
    }
    private fun armFrameTimeout() {
        preparedAt = android.os.SystemClock.elapsedRealtime()
        window.decorView.removeCallbacks(frameTimeout); window.decorView.postDelayed(frameTimeout, 6000)
    }
    private fun releaseHold() {
        if (!holdForFrame) return
        holdForFrame = false; window.decorView.removeCallbacks(frameTimeout)
        player.play()
    }

    private fun seekBy(ms: Long) {
        val to = (player.currentPosition + ms).coerceIn(0, player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE)
        player.seekTo(to)
        seekFlash = (if (ms > 0) "+" else "−") + "${kotlin.math.abs(ms) / 1000}s"
        seekFlashAt = android.os.SystemClock.uptimeMillis()
    }

    // Pause once hidden, not when the (translucent) quick panel opens over the video.
    // (Not while the Cast player is briefly in front of us, starting Google Home's now playing.)
    override fun onStart() { super.onStart(); PlayerRoom.active = true; if (behind) reattach() }
    override fun onResume() {
        super.onResume()
        // Back from the Cast screen that pushed in front of us: carry on as before.
        if (android.os.SystemClock.uptimeMillis() - bouncedAt < 4000 && playingWhenStopped && !reattaching) { holdForFrame = false; player.play() }
        bouncedAt = 0L
        if (decoyLost) scheduleRelaunch()
    }
    override fun onPause() {
        super.onPause(); pausedAt = android.os.SystemClock.uptimeMillis()
        // Told to the server right away: Home (on its way to the front) waits for it.
        if (prepared) reportWhere(!player.isPlaying)
    }

    /** Where this episode or film is now, to Jellyfin. */
    private fun reportWhere(paused: Boolean) {
        if (!jfMode) return
        val i = itemId; val p = player.currentPosition * 10_000; val s = session
        WatchReports.send { jf.reportProgress(i, p, paused, s) }
    }
    override fun onStop() {
        super.onStop(); PlayerRoom.active = false; PlayerRoom.release()
        playingWhenStopped = player.playWhenReady
        if (!isChangingConfigurations && !decoyStarting) {
            player.pause()
            // Behind something now: lets go of the picture (Home's previews need the video chip),
            // keeps its place, sound and subtitle choices.
            if (pane == null && pipInput == null && !isFinishing && prepared) {
                behind = true; videoView?.player = null
                online.ghostnode.tvlauncher.ui.PreviewGate.releasedAt = android.os.SystemClock.elapsedRealtime()
                reportWhere(true)
            }
        }
    }

    // ---- Open, but behind something else (Home, an app) ------------------------------------
    /** Not on screen: paused, without its picture, until [comeBack]. */
    private var behind = false
    private var reattaching = false
    private var playOnReturn = false

    /** To the front again, and plays on. */
    private fun comeBack() {
        if (isFinishing) return
        if (!behind) { if (!player.isPlaying) { holdForFrame = false; player.play() }; return }
        playOnReturn = true
        runCatching { getSystemService(android.app.ActivityManager::class.java).moveTaskToFront(taskId, 0) }
            .onFailure { Log.w(TAG, "couldn't come to the front", it) }
    }

    /** On screen again: the picture back where it was, sound with it. */
    private fun reattach() {
        behind = false
        val play = playOnReturn || (playingWhenStopped && android.os.SystemClock.uptimeMillis() - bouncedAt < 4000)
        playOnReturn = false; reattaching = true
        if (play) holdUntilFrame(armNow = false)
        // Home's preview lets go of the video chip as we come up: a moment before we take it (see onCreate).
        window.decorView.postDelayed({
            val wait = (1500 - (android.os.SystemClock.elapsedRealtime() - online.ghostnode.tvlauncher.ui.PreviewGate.releasedAt)).coerceIn(0, 1500)
            window.decorView.postDelayed({
                reattaching = false
                if (behind || isFinishing || isDestroyed) return@postDelayed
                Log.i(TAG, "picture back at ${player.currentPosition}ms, after ${wait}ms")
                videoView?.player = player
                // A new decoder must start at a whole picture, so seek; and a little back, because
                // ExoPlayer skips a seek to where it already is. (Skipped, the picture stood still
                // up to 15 s, until the video's next whole picture, with the sound going on.)
                player.currentPosition.let { if (it > 0) player.seekTo((it - 50).coerceAtLeast(0)) }
                if (holdForFrame) armFrameTimeout()
            }, wait)
        }, 100)
    }

    /** Back: the player steps behind and stays open where it is (its card's X closes it). */
    private fun stepBack() {
        if (pane != null || pipInput != null || shortsMode || testUrl != null || !prepared || player.playbackState == Player.STATE_ENDED ||
            player.playerError != null || !moveTaskToBack(true)) finish()
    }

    private var pausedAt = 0L
    private var bouncedAt = 0L
    private var playingWhenStopped = false

    /**
     * The TV's Cast screen came to the front by itself (its web player crashed and
     * restarted, with our session still on it). It's black and takes the remote's keys,
     * so put the video back on top. Only right after it pushed in front of our player:
     * a cast you start yourself from a phone ends our session first and is left alone.
     */
    fun castCameUp() {
        if (decoyStarting || decoy?.live != true || isFinishing) return
        if (android.os.SystemClock.uptimeMillis() - pausedAt > 3000) return
        // A moment's wait: a cast from a phone ends our session meanwhile (then leave it be).
        window.decorView.postDelayed({ castStillUp() }, 800)
    }

    private fun castStillUp() {
        if (decoyStarting || decoy?.live != true || isFinishing ||
            lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
        Log.i(TAG, "cast screen came up by itself: back to the video")
        bouncedAt = android.os.SystemClock.uptimeMillis()
        // onStop may not have run yet: remember whether the video was playing.
        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) playingWhenStopped = player.playWhenReady
        toFront()
    }

    // ---- Google Home now playing (see CastDecoy) ----------------------------------
    private var decoy: CastDecoy? = null
    private var decoyStarting = false
    private var startedDecoy = false
    private var decoyLoadedId: String? = null
    private var prepareAfter = 0L
    private var prepared = false
    private val decoyTick = object : Runnable {
        override fun run() {
            decoy?.drift(player.currentPosition, player.isPlaying)
            window.decorView.postDelayed(this, 10_000)
        }
    }

    private fun prepareOnce() {
        if (prepared || isFinishing) return
        val left = prepareAfter - android.os.SystemClock.elapsedRealtime()
        if (left > 0) { window.decorView.postDelayed({ prepareOnce() }, left); return }
        prepared = true; player.prepare()
        if (holdForFrame) armFrameTimeout()
    }

    private fun startDecoy(pic: android.graphics.Bitmap? = null, at: android.graphics.Rect? = null) {
        if (!startedDecoy) { CastDecoy.active++; startedDecoy = true }
        decoyStarting = true
        DecoyCover.show(pic, at)
        // However it goes, the video starts within 10 s.
        window.decorView.postDelayed({ if (decoyStarting) { Log.w(TAG, "cast session slow, starting anyway"); toFront(); decoyDone() } }, 10_000)
        decoy = CastDecoy(object : CastDecoy.Listener {
            override fun decoyReady() = runOnUiThread {
                Log.i(TAG, "cast session up, player back to front")
                decoyFails = 0
                toFront()
                if (decoyStarting) window.decorView.postDelayed({ decoyDone() }, 700)
            }
            override fun failed() = runOnUiThread { if (decoyStarting) { toFront(); decoyDone() }; decoyFails++; decoyGone("cast connection lost") }
            override fun remotePlay() = runOnUiThread { Log.i(TAG, "google home: play"); holdForFrame = false; player.play() }
            override fun remotePause() = runOnUiThread { Log.i(TAG, "google home: pause"); holdForFrame = false; player.pause(); osd = true }
            override fun remoteSeek(ms: Long) = runOnUiThread {
                if (kotlin.math.abs(player.currentPosition - ms) < 1500) return@runOnUiThread
                Log.i(TAG, "google home: seek to $ms"); player.seekTo(ms); osd = true
            }
            override fun remoteSkip(id: String) = runOnUiThread {
                if (id == itemId) return@runOnUiThread
                val to = listOfNotNull(nextEpisode, prevEpisode).firstOrNull { it.id == id } ?: return@runOnUiThread
                Log.i(TAG, "google home: skip to ${to.id}"); switchTo(to)
            }
            // The session ended from outside. Usually Android killed the TV's Cast receiver for
            // memory (opening menus or other apps), not "Stop casting": keep playing, and bring
            // Google Home's now playing back at the next quiet moment.
            override fun remoteStop() = runOnUiThread { decoyGone("cast session ended") }
        }).also { it.start() }
        window.decorView.removeCallbacks(decoyTick)
        window.decorView.postDelayed(decoyTick, 10_000)
    }

    // ---- Bringing Google Home's now playing back after the Cast session was lost ----
    private var decoyItem: Jellyfin.Item? = null
    private var decoyLost = false
    private var decoyFails = 0
    private var lastRelaunch = 0L
    private val relaunch = Runnable { relaunchDecoy() }

    private fun decoyGone(why: String) {
        if (isFinishing) return
        Log.i(TAG, "google home now playing lost ($why)")
        decoy?.stop(); decoy = null; decoyLoadedId = null
        // Cast unreachable several times in a row: leave it for this video.
        decoyLost = decoyFails < 3
        if (decoyLost) scheduleRelaunch()
    }

    private fun scheduleRelaunch(ms: Long = 1500) {
        window.decorView.removeCallbacks(relaunch); window.decorView.postDelayed(relaunch, ms)
    }

    /**
     * Restarting brings the Cast player to the front for a moment, so it waits for a quiet
     * moment: the video paused, with our player on screen (not while you're watching).
     */
    private fun relaunchDecoy() {
        if (!decoyLost || isFinishing || decoyStarting || decoy != null) return
        if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) || player.playWhenReady) return
        val wait = 15_000 - (android.os.SystemClock.elapsedRealtime() - lastRelaunch)
        if (wait > 0) { scheduleRelaunch(wait); return }
        lastRelaunch = android.os.SystemClock.elapsedRealtime(); decoyLost = false
        Log.i(TAG, "restarting google home now playing")
        // The Cast screen shows for a moment: cover it with the paused picture, not black.
        snapshotVideo { pic, at ->
            if (isFinishing || decoy != null || decoyStarting) return@snapshotVideo
            startDecoy(pic, at)
            decoyItem?.let { decoyLoad(it, player.currentPosition, prevEpisode, nextEpisode) }
        }
    }

    private var videoView: PlayerView? = null

    /** The video's current frame and where it is on screen (null if it can't be copied, e.g. protected). */
    private fun snapshotVideo(done: (android.graphics.Bitmap?, android.graphics.Rect?) -> Unit) {
        val sv = videoView?.videoSurfaceView as? android.view.SurfaceView
        val pv = videoView
        if (sv == null || pv == null || sv.width == 0 || sv.height == 0 || pv.scaleX != 1f || pv.scaleY != 1f) { done(null, null); return }
        val loc = IntArray(2); sv.getLocationOnScreen(loc)
        val at = android.graphics.Rect(loc[0], loc[1], loc[0] + sv.width, loc[1] + sv.height)
        val bmp = try { android.graphics.Bitmap.createBitmap(sv.width, sv.height, android.graphics.Bitmap.Config.ARGB_8888) } catch (_: Throwable) { done(null, null); return }
        try {
            android.view.PixelCopy.request(sv, bmp, { r -> done(if (r == android.view.PixelCopy.SUCCESS) bmp else null, at) },
                android.os.Handler(mainLooper))
        } catch (_: Throwable) { done(null, null) }
    }

    /** Back on top of the Cast player, if it's in front of us. */
    private fun toFront() {
        if (isFinishing || lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
        // No "user leaving" hint, so the Cast player keeps playing in the background.
        startActivity(Intent(this, PlayerActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_USER_ACTION))
    }

    private fun decoyDone() {
        if (!decoyStarting) return
        decoyStarting = false
        DecoyCover.hide()
        prepareOnce()
    }

    private fun decoyMeta(i: Jellyfin.Item): CastDecoy.Meta {
        val ep = i.type == "Episode"
        val dur = (i.runTimeTicks / 10_000).takeIf { it > 0 } ?: player.duration.takeIf { it > 0 && i.id == itemId } ?: 3 * 3600_000L
        return CastDecoy.Meta(
            id = i.id,
            title = if (ep) i.name else i.title,
            subtitle = if (ep) i.subtitle.substringBefore(" · ").let { "${i.seriesName ?: ""} · $it · Ghost TV".trim(' ', '·') } else listOfNotNull(i.year?.toString(), "Ghost TV").joinToString(" · "),
            series = i.seriesName, season = i.season, episode = i.episode,
            image = jf.cardUrl(i, 640) ?: jf.backdropUrl(i, 640), durationMs = dur, episodeType = ep,
        )
    }

    /** Google Home's now playing: [i] at [posMs], with its neighbouring episodes queued for next/previous. */
    private fun decoyLoad(i: Jellyfin.Item, posMs: Long, prev: Jellyfin.Item? = null, next: Jellyfin.Item? = null) {
        decoyItem = i
        val d = decoy ?: return
        val key = "${i.id}|${prev?.id}|${next?.id}"
        if (decoyLoadedId == key) return
        decoyLoadedId = key
        d.load(decoyMeta(i), prev?.let(::decoyMeta), next?.let(::decoyMeta), posMs, player.playWhenReady || holdForFrame)
    }

    override fun onDestroy() {
        restoreTvVol()
        val pos = player.currentPosition * 10_000
        if (jfMode) { val i = itemId; val s = session; WatchReports.send { jf.reportStopped(i, pos, s) } }
        else ytId?.let { id -> if (yt != null) { val ms = player.currentPosition; val c = applicationContext; thread { YouTubePlugin.history(c, id, ms) } } }
        Log.i(TAG, "release at ${player.currentPosition}ms")
        if (current === this) current = null
        live.remove(this)
        if (pipInput != null && quietEnd) HdmiWindow.colorRange(HdmiWindow.RANGE_AUTO)
        // Its Multiview pane shows Home again.
        if (pane != null && livePane.decrementAndGet() <= 0) MultiViewActivity.panePlayer.value = null
        window.decorView.removeCallbacks(decoyTick); window.decorView.removeCallbacks(relaunch)
        decoy?.stop(); decoy = null
        DecoyCover.hide()
        if (startedDecoy) CastDecoy.active--
        mediaSession?.release(); mediaSession = null
        player.release()
        Log.i(TAG, "released")
        // Home previews wait a moment after the player lets go of the decoder too.
        online.ghostnode.tvlauncher.ui.PreviewGate.releasedAt = android.os.SystemClock.elapsedRealtime()
        super.onDestroy()
    }

    // ---- UI: laid out like the Jellyfin web player ---------------------------------

    private var accent = JF_BLUE
    // Web player settings menu (Aspect Ratio, Playback Speed, Quality, Repeat Mode, Playback Info)
    private var aspect by mutableIntStateOf(0)          // 0 Auto, 1 Zoom, 2 Stretch
    private var portrait by mutableStateOf(false)
    private var trueAspect by mutableStateOf<Float?>(null)   // an upright stream's own width/height: its shape on screen
    private var uprightStream = false                        // the video's versions are upright (quality = width)
    private var quality by mutableIntStateOf(0)         // bitrate in bps, 0 = Auto (direct play)
    private var repeat by mutableIntStateOf(0)          // 0 None, 1 Repeat one, 2 Repeat all
    private var showInfo by mutableStateOf(false)
    private var nextEpisode: Jellyfin.Item? = null

    private lateinit var settings: Prefs
    /** Direct play, or the server's HLS at the chosen quality. */
    private fun mediaItem(uri: String): MediaItem =
        MediaItem.Builder().setUri(uri).setMediaId(itemId).setMediaMetadata(meta).build()

    /** Title, show, episode and artwork for the media session (Google Home, quick panel). */
    private fun publishMeta(i: Jellyfin.Item) {
        meta = MediaMetadata.Builder()
            .setTitle(if (i.type == "Episode") i.name else i.title)
            .setDisplayTitle(i.title)
            .setArtist(if (i.type == "Episode") i.seriesName else i.year?.toString())
            .setSubtitle(if (i.type == "Episode") i.subtitle else i.year?.toString())
            .setDescription(i.overview)
            .setAlbumTitle(if (i.type == "Episode" && i.season != null) "Season ${i.season}" else null)
            .setTrackNumber(i.episode).setDiscNumber(i.season)
            .setArtworkUri((jf.cardUrl(i, 640) ?: jf.backdropUrl(i, 640))?.let(Uri::parse))
            .setMediaType(if (i.type == "Episode") MediaMetadata.MEDIA_TYPE_TV_SHOW else MediaMetadata.MEDIA_TYPE_MOVIE)
            .build()
        decoyLoad(i, player.currentPosition)
        val cur = player.currentMediaItem ?: return
        if (cur.mediaId == i.id && cur.mediaMetadata != meta)
            player.replaceMediaItem(player.currentMediaItemIndex, cur.buildUpon().setMediaMetadata(meta).build())
    }

    private var testUrl: String? = null
    /** A YouTube video (through the YouTube plugin) instead of a Jellyfin item. */
    private var ytId: String? = null
    private var ytRetried = false
    /** What the plugin gave for it (Entry.play): title, author, streams... */
    private var yt by mutableStateOf<org.json.JSONObject?>(null)
    // Title/author shown in the OSD; the streams client often omits them, so they're filled
    // from the video's details a moment later without holding up playback.
    private var ytTitle by mutableStateOf("")
    private var ytAuthor by mutableStateOf("")
    // YouTube chapters, SponsorBlock segments and "more videos" rows, filled from the plugin.
    private var ytChapters by mutableStateOf<List<Jellyfin.Chapter>>(emptyList())
    private var ytSegments by mutableStateOf<List<Jellyfin.Segment>>(emptyList())
    private var ytRows by mutableStateOf<org.json.JSONArray?>(null)
    // Autoplay: YouTube's own next pick for this video (the watch page's autoplay video), else
    // the first suggestion. ytEnded = this video ran out and the countdown is on.
    private var ytNext by mutableStateOf<org.json.JSONObject?>(null)
    private var ytEnded by mutableStateOf(false)
    private var ytAutoplay by mutableStateOf(true)

    // ---- YouTube Shorts: a vertical queue; Up/Down are the app's swipes, a Short loops or moves on ----
    private val shorts = androidx.compose.runtime.mutableStateListOf<org.json.JSONObject>()
    private var shortsAt by mutableIntStateOf(0)
    private var shortsMore: String? = null          // the plugin's key for the next page of the Shorts feed
    @Volatile private var shortsLoading = false
    private var shortsFeedTried = false
    private var shortDir by mutableIntStateOf(0)    // the last swipe: 1 next (slides up from below), -1 previous
    private var shortFrame by mutableStateOf(true)  // the new Short's picture is on screen (the slide-in still covers it until then)
    private var shortsAuto by mutableStateOf(true)
    /** A menu or panel is up: Up/Down belong to it, not to the Shorts swipe. */
    private var overlayUp = false
    private val shortsMode get() = ytId != null && shorts.isNotEmpty()

    private fun toggleShortsAuto() {
        shortsAuto = !shortsAuto; settings.ytShortsAuto = shortsAuto
        online.ghostnode.tvlauncher.core.Notify.toast(if (shortsAuto) "Autoplay Shorts turned on" else "Autoplay Shorts turned off")
    }

    private fun shortGo(d: Int) {
        val n = shortsAt + d
        if (n < 0) return
        if (n >= shorts.size) { loadMoreShorts(); online.ghostnode.tvlauncher.core.Notify.toast(if (shortsLoading) "Loading more Shorts…" else "No more Shorts"); return }
        Log.i(TAG, "shorts: ${if (d > 0) "next" else "previous"} ${n + 1}/${shorts.size}")
        shortDir = d; shortFrame = false; shortsAt = n
        playYtVideo(shorts[n].optString("id"))
        if (shorts.size - n <= 3) loadMoreShorts()
    }

    /** More Shorts at the end of the queue: the Shorts feed, page by page. */
    private fun loadMoreShorts() {
        if (shortsLoading || (shortsFeedTried && shortsMore == null)) return
        shortsLoading = true
        val c = applicationContext; val key = shortsMore
        thread(name = "shorts") {
            val r = runCatching { if (key != null) YouTubePlugin.browse(c, "more", key) else YouTubePlugin.browse(c, "shorts") }.getOrNull()
            val rows = r?.let { online.ghostnode.tvlauncher.ui.ytRows(it) }.orEmpty()
            val got = rows.flatMap { online.ghostnode.tvlauncher.ui.ytItems(it) }.filter { !it.optBoolean("live") }
            runOnUiThread {
                shortsFeedTried = true; shortsLoading = false
                shortsMore = rows.firstOrNull()?.optString("more")?.takeIf { it.isNotBlank() }
                val have = shorts.map { it.optString("id") }.toHashSet()
                got.filter { have.add(it.optString("id")) }.forEach { shorts.add(it.put("shorts", true)) }
                Log.i(TAG, "shorts: ${got.size} more (queue ${shorts.size})${if (r?.has("error") == true) " error ${r.optString("error")}" else ""}")
            }
        }
    }
    // Your YouTube account's view of this video (needs sign-in): like status 0/1 like/2 dislike.
    private var ytLike by mutableStateOf(0)
    private var ytSubscribed by mutableStateOf(false)
    private var ytChannelId by mutableStateOf("")
    private var ytSignedIn by mutableStateOf(false)

    private fun applyYtQuality(h: Int) {
        val q = if (h > 0) h else Int.MAX_VALUE
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().run {
            when {
                // Without the sideways trick: never taller than the chip shows (2176).
                !FreshCodecRenderers.rotatedHw -> setMaxVideoSize(FreshCodecRenderers.MAX_W, minOf(q, FreshCodecRenderers.MAX_H))
                // "1080p" of an upright video is 1080 wide (1080x1920), as on YouTube.
                uprightStream -> setMaxVideoSize(q, Int.MAX_VALUE)
                else -> setMaxVideoSize(Int.MAX_VALUE, q)
            }
        }.build()
    }

    /**
     * The picture's shape. An upright stream is shown at its own width/height (with its pixel
     * shape): the decoder may have been told it on its side and then reports that landscape
     * size (build 190 came out stretched). Any upright shape keeps its proportions; a stream
     * marked to be turned (phone video) or a landscape one goes by the decoder's size as before.
     */
    private fun setShape(f: androidx.media3.common.Format?) {
        trueAspect = if (f != null && f.width > 0 && f.height > f.width && f.rotationDegrees % 180 == 0)
            f.width * (if (f.pixelWidthHeightRatio > 0f) f.pixelWidthHeightRatio else 1f) / f.height else null
        if (trueAspect != null) portrait = true
    }
    /** Jellyfin's own item (not the test clip, not YouTube): reports, episodes, Google Home. */
    private val jfMode get() = testUrl == null && ytId == null

    private fun ytFailed(why: String) {
        Log.w(TAG, "youtube ${ytId}: $why")
        online.ghostnode.tvlauncher.core.Notify.toast(why, long = true)
        finish()
    }

    /** Asks the YouTube plugin for the streams, then plays them (installs the plugin the first time). */
    private fun loadYouTube(startMs: Long) {
        val id = ytId ?: return
        val c = applicationContext
        thread(name = "youtube") {
            if (!YouTubePlugin.ready(c)) Log.i(TAG, "youtube plugin: ${YouTubePlugin.check(c, install = true)}")
            val r = YouTubePlugin.play(c, id)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val err = r.optString("error").takeIf { it.isNotBlank() }
                    ?: if (r.optBoolean("unplayable")) r.optString("reason").ifBlank { "YouTube won't play this video" } else null
                if (err != null) return@runOnUiThread ytFailed(err)
                meta = MediaMetadata.Builder().setTitle(r.optString("title")).setDisplayTitle(r.optString("title"))
                    .setArtist(r.optString("author")).setArtworkUri(Uri.parse("https://i.ytimg.com/vi/$id/hqdefault.jpg")).build()
                val src = runCatching { ytSource(r) }.onFailure { Log.w(TAG, "youtube source", it) }.getOrNull()
                    ?: return@runOnUiThread ytFailed(if (r.optBoolean("sabrOnly")) "This video only comes in YouTube's newest stream format, which Ghost TV's player can't play yet"
                        else "Nothing playable for this video")
                yt = r
                ytTitle = r.optString("title"); ytAuthor = r.optString("author")
                ytChapters = emptyList(); ytSegments = emptyList(); ytRows = null
                // Title/author (the streams client omits them), chapters and suggestions, off the main path.
                thread {
                    val d = YouTubePlugin.details(c, id)
                    val chList = ArrayList<Jellyfin.Chapter>()
                    d.optJSONArray("chapters")?.let { a -> for (k in 0 until a.length()) a.optJSONObject(k)?.let { ch ->
                        chList.add(Jellyfin.Chapter(ch.optString("title"), ch.optLong("startMs"))) } }
                    val t = d.optString("title"); val au = d.optString("author"); val rows = d.optJSONArray("rows")
                    val next = d.optJSONObject("next")?.takeIf { it.optString("id").isNotBlank() && it.optString("id") != id }
                        ?: rows?.let { a -> (0 until a.length()).asSequence().mapNotNull { a.optJSONObject(it)?.optJSONArray("items") }
                            .flatMap { its -> (0 until its.length()).asSequence().mapNotNull { its.optJSONObject(it) } }
                            .firstOrNull { it.optString("id").isNotBlank() && it.optString("id") != id && !it.optBoolean("live") } }
                    val signed = YouTubePlugin.signInState(c).optBoolean("signedIn")
                    runOnUiThread {
                        if (ytId == id && !isFinishing) {
                            ytSignedIn = signed; ytLike = d.optInt("likeStatus"); ytSubscribed = d.optBoolean("subscribed")
                            ytChannelId = d.optString("channelId")
                        }
                        if (ytId != id || isFinishing) return@runOnUiThread
                        if (ytTitle.isBlank() && t.isNotBlank()) { ytTitle = t; meta = meta.buildUpon().setTitle(t).setDisplayTitle(t).build() }
                        if (ytAuthor.isBlank() && au.isNotBlank()) { ytAuthor = au; meta = meta.buildUpon().setArtist(au).build() }
                        // The now playing card, phones and Google Home get the name too (same video, only its label).
                        player.currentMediaItem?.takeIf { it.mediaId == itemId && it.mediaMetadata != meta }?.let {
                            player.replaceMediaItem(player.currentMediaItemIndex, it.buildUpon().setMediaMetadata(meta).build()) }
                        if (chList.size > 1) ytChapters = chList
                        ytRows = rows
                        ytNext = next
                    }
                }
                // SponsorBlock segments to auto-skip (when enabled).
                if (settings.ytSkipSponsors) thread {
                    val a = YouTubePlugin.sponsor(c, id, settings.ytSponsorCats).optJSONArray("segments")
                    val segList = ArrayList<Jellyfin.Segment>()
                    if (a != null) for (k in 0 until a.length()) a.optJSONObject(k)?.let { s ->
                        if (s.optString("action", "skip") == "skip" && s.optLong("endMs") > s.optLong("startMs"))
                            segList.add(Jellyfin.Segment(s.optString("category").ifBlank { "sponsor" }.replaceFirstChar { it.uppercase() },
                                s.optLong("startMs"), s.optLong("endMs")))
                    }
                    runOnUiThread { if (ytId == id && !isFinishing) ytSegments = segList }
                }
                // Default to the original audio language (the plugin found it); otherwise
                // ExoPlayer may pick a dubbed track from the manifest, which isn't ordered.
                r.optString("audioLanguage").ifBlank { null }?.let { lang ->
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setPreferredAudioLanguage(lang).build()
                    Log.i(TAG, "youtube preferred audio: $lang")
                }
                Log.i(TAG, "youtube $id: ${r.optString("title")} (${if (r.optBoolean("live")) "live" else "video"}, ${r.optString("client")}, " +
                    "${if (r.has("mpd")) "dash" else if (r.has("hls")) "hls" else "dash url"}, skipped ${r.optJSONArray("skippedClients")})")
                applyYtQuality(settings.ytQuality)
                player.setMediaSource(src, startMs.coerceAtLeast(0))
                if (prepared) player.prepare() else prepareOnce()   // (a retry: prepare again)
            }
        }
    }

    /** DASH (the manifest the plugin builds), HLS (live) or a DASH link, fetched as SmartTube's player does. */
    @androidx.annotation.OptIn(UnstableApi::class)
    private fun ytSource(r: org.json.JSONObject): androidx.media3.exoplayer.source.MediaSource? {
        val ua = r.optString("httpUserAgent").ifBlank { r.optString("userAgent") }.ifBlank { null }
        val http = androidx.media3.datasource.DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)
            .apply { if (ua != null) setUserAgent(ua) }
        val ds = androidx.media3.datasource.DefaultDataSource.Factory(this, http)
        val item = MediaItem.Builder().setMediaId(itemId).setMediaMetadata(meta)
        val mpd = r.optString("mpd").ifBlank { null }
        val hls = r.optString("hls").ifBlank { null }
        val dashUrl = r.optString("dashUrl").ifBlank { null }
        val live = r.optBoolean("live")
        fun fromMpd(text: String): androidx.media3.exoplayer.source.MediaSource {
            val uri = Uri.parse("https://www.youtube.com/watch?v=$ytId")
            val m = androidx.media3.exoplayer.dash.manifest.DashManifestParser().parse(uri, text.byteInputStream())
            return androidx.media3.exoplayer.dash.DashMediaSource.Factory(ds)
                .createMediaSource(m, item.setUri(uri).setMimeType(androidx.media3.common.MimeTypes.APPLICATION_MPD).build())
        }
        return when {
            mpd != null && !live -> fromMpd(mpd)
            hls != null -> androidx.media3.exoplayer.hls.HlsMediaSource.Factory(ds).createMediaSource(item.setUri(hls).build())
            dashUrl != null -> androidx.media3.exoplayer.dash.DashMediaSource.Factory(ds).createMediaSource(item.setUri(dashUrl).build())
            mpd != null -> fromMpd(mpd)
            else -> null
        }
    }
    /** The video is moving aside / growing back for an overlay: hold UI updates meanwhile. */
    @Volatile private var gliding = false

    /** Scale and move [v] so the whole frame fits the free area [room] (l, t, r, b fractions), centred. */
    private fun fitInto(v: PlayerView, room: FloatArray) {
        val w = v.width.toFloat(); val h = v.height.toFloat()
        val (l, t, r, b) = room.toList()
        val sc = minOf(1f - l - r, 1f - t - b).coerceIn(0.1f, 1f)
        v.pivotX = w / 2; v.pivotY = h / 2
        v.scaleX = sc; v.scaleY = sc
        v.translationX = w * (l + (1f - l - r) / 2f) - w / 2
        v.translationY = h * (t + (1f - t - b) / 2f) - h / 2
    }
    private fun startUrl(id: String): String = testUrl ?:
        if (quality == 0) { method = "DirectPlay"; triedHls = false; jf.directStreamUrl(id) }
        else { method = "Transcode"; triedHls = true; jf.hlsUrl(id, session, quality) }

    private fun changeQuality(bps: Int) {
        if (!jfMode) return   // Jellyfin's transcoding only (YouTube: its own formats)
        quality = bps; settings.playerQuality = bps
        val pos = player.currentPosition
        if (bps == 0) { method = "DirectPlay"; triedHls = false; player.setMediaItem(mediaItem((jf.directStreamUrl(itemId))), pos) }
        else { method = "Transcode"; triedHls = true; player.setMediaItem(mediaItem((jf.hlsUrl(itemId, session, bps))), pos) }
        holdUntilFrame(armNow = true); player.prepare()
    }
    private var sleepAtMs by mutableLongStateOf(0L)   // wall clock; 0 = off; -1 = end of this video

    /** Switch the player to another YouTube video (from the "more videos" panel). */
    private fun playYtVideo(id: String) {
        if (id.isBlank() || id == ytId) return
        ytId = id
        yt = null; ytTitle = ""; ytAuthor = ""; ytChapters = emptyList(); ytSegments = emptyList(); ytRows = null
        ytLike = 0; ytSubscribed = false; ytChannelId = ""
        ytNext = null; ytEnded = false
        ytRetried = false
        runCatching { player.stop(); player.clearMediaItems() }
        loadYouTube(0)
    }

    private fun playOther(i: Jellyfin.Item) = switchTo(i)

    // Up Next (Jellyfin web's upNextDialog): shown near the end of an episode.
    private var upNextHidden by mutableStateOf(false)
    private var upNextShown by mutableStateOf(false)
    private var skipShown by mutableStateOf(false)

    /** Plays [next] in this player: report the old one stopped, start the new one. */
    private fun switchTo(next: Jellyfin.Item) {
        val oldId = itemId; val oldPos = player.currentPosition * 10_000; val oldSession = session
        WatchReports.send { jf.reportStopped(oldId, oldPos, oldSession) }
        session = UUID.randomUUID().toString().replace("-", "")
        method = "DirectPlay"; triedHls = false
        upNextHidden = false; upNextShown = false; nextEpisode = null
        if (sleepAtMs == -1L) sleepAtMs = 0L
        itemId = next.id
        prevEpisode = null
        val startMs = if (next.played) 0L else next.positionTicks / 10_000
        decoyLoad(next, startMs)
        publishMeta(next)
        Log.i(TAG, "next item=${next.id} at ${startMs}ms")
        player.setMediaItem(mediaItem((startUrl(next.id))), startMs)
        holdUntilFrame(armNow = true); player.prepare()
        val s = session; val m = method
        WatchReports.send { jf.reportStart(next.id, startMs * 10_000, m, s) }
        osd = true
    }

    @Composable
    private fun PipChooser(ins: List<Pip.Input>) {
        val first = remember { FocusRequester() }
        BackHandler { pipChoices = null; osd = true }
        LaunchedEffect(Unit) { delay(60); runCatching { first.requestFocus() } }
        Box(Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.Center) {
            Column(Modifier.width(760.dp).clip(RoundedCornerShape(28.dp)).background(Color(0xF01A1C22)).padding(40.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Picture on picture", style = osdText.copy(fontSize = 40.sp, fontWeight = FontWeight.Medium))
                Text("Show this video in a corner over", style = osdText.copy(fontSize = 26.sp, color = Color(0xB3FFFFFF)))
                Spacer(Modifier.height(4.dp))
                ins.forEachIndexed { i, input ->
                    Box(if (i == 0) Modifier.focusRequester(first) else Modifier) { MenuRow(input.label, "Connected") { enterPip(input.id) } }
                }
            }
        }
    }

    /**
     * Picture in picture: the HDMI input full screen (the hardware plane, through a hole in this
     * window) and the video in a corner (TextureView), with small TV-sized controls.
     */
    @Composable
    private fun PipScreen(input: String) {
        var live by remember(input) { mutableStateOf(false) }
        var status by remember(input) { mutableStateOf("Opening HDMI…") }
        var title by remember { mutableStateOf("") }
        LaunchedEffect(itemId) {
            title = if (testUrl != null) "Test clip" else if (ytId != null) ytTitle.ifBlank { yt?.optString("title").orEmpty() }
                else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { jf.item(itemId)?.let { titleLine(it) } }.getOrNull() } ?: ""
        }
        var pos by remember { mutableLongStateOf(0L) }
        var dur by remember { mutableLongStateOf(0L) }
        var playing by remember { mutableStateOf(true) }
        LaunchedEffect(Unit) { while (true) { pos = player.currentPosition; dur = player.duration.coerceAtLeast(0L); playing = player.isPlaying || holdForFrame; delay(250) } }
        var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
        LaunchedEffect(pipHudUntil) { while (System.currentTimeMillis() < pipHudUntil) { now = System.currentTimeMillis(); delay(250) }; now = System.currentTimeMillis() }
        val hud = !playing || now < pipHudUntil
        LaunchedEffect(seekFlashAt) { if (seekFlash != null) { delay(900); seekFlash = null } }
        // HDMI full screen; under an app the TV shows limited-range HDMI washed out unless told.
        LaunchedEffect(live) {
            if (!live) return@LaunchedEffect
            HdmiWindow.colorRange(HdmiWindow.RANGE_LIMITED)
            for (d in longArrayOf(0, 450, 1500, 4000)) { delay(d); HdmiWindow.full() }
        }
        Box(Modifier.fillMaxSize().drawBehind { drawRect(Color.Transparent, blendMode = androidx.compose.ui.graphics.BlendMode.Clear) }) {
            // Only opens the input (the TV draws HDMI itself, under this window: HdmiWindow).
            AndroidView(factory = { c ->
                android.media.tv.TvView(c).apply {
                    setZOrderOnTop(true)
                    isFocusable = false; descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    setCallback(object : android.media.tv.TvView.TvInputCallback() {
                        // Sound at full volume, like the video (TCL keeps a muted input muted: Home's
                        // picture-settings restore opens inputs with the volume at 0).
                        override fun onVideoAvailable(inputId: String) { live = true; runCatching { setStreamVolume(hdmiOn()) }; Log.i(TAG, "pip: $inputId live") }
                        override fun onVideoUnavailable(inputId: String, reason: Int) { live = false; status = "Waiting for the HDMI picture…" }
                        override fun onConnectionFailed(inputId: String) { live = false; status = "Couldn't open this input" }
                        override fun onDisconnected(inputId: String) { live = false; status = "Input closed" }
                    })
                    tune(input, android.media.tv.TvContract.buildChannelUriForPassthroughInput(input))
                    setStreamVolume(hdmiOn())
                }.also { pipTv = it }
            }, onRelease = { if (pipTv === it) pipTv = null; runCatching { it.reset() } }, modifier = Modifier.fillMaxSize())
            if (!live) Text(status, style = osdText.copy(fontSize = 28.sp), modifier = Modifier.align(Alignment.Center)
                .clip(RoundedCornerShape(20.dp)).background(Color(0xCC000000)).padding(horizontal = 32.dp, vertical = 18.dp))

            val corner = pipCorner
            val top = corner == 0 || corner == 1
            val left = corner == 0 || corner == 3
            val align = when (corner) { 0 -> Alignment.TopStart; 1 -> Alignment.TopEnd; 2 -> Alignment.BottomEnd; else -> Alignment.BottomStart }
            @Composable fun Hints() = androidx.compose.animation.AnimatedVisibility(hud, enter = fadeIn(), exit = fadeOut()) {
                Column(Modifier.padding(vertical = 14.dp).clip(RoundedCornerShape(18.dp)).background(Color(0xCC0B0C10)).padding(horizontal = 22.dp, vertical = 12.dp),
                    horizontalAlignment = if (left) Alignment.Start else Alignment.End) {
                    val h = osdText.copy(fontSize = 20.sp, color = Color(0xD9FFFFFF))
                    Text("OK  play / pause     ◀ ▶  seek", style = h)
                    Text("▲  full screen     ▼  sound & corner     Back  close", style = h)
                }
            }
            /** The sound menu: video and HDMI, each with its own level and mute, and the corner. */
            @Composable fun SoundMenu() = androidx.compose.animation.AnimatedVisibility(pipMenu, enter = fadeIn(), exit = fadeOut()) {
                Column(Modifier.fillMaxWidth().padding(vertical = 14.dp).clip(RoundedCornerShape(22.dp)).background(Color(0xF0121318)).padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Sound", style = osdText.copy(fontSize = 24.sp, fontWeight = FontWeight.Medium))
                    @Composable fun MixRow(i: Int, icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, level: Int?, muted: Boolean, value: String) {
                        val on = pipRow == i
                        val fg = if (on) Color.Black else Color.White
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (on) Color.White else Color(0x22FFFFFF))
                            .padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (muted) Icons.Rounded.VolumeOff else icon, null, tint = if (muted) Color(0xFFE5484D) else fg, modifier = Modifier.size(30.dp))
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(label, style = osdText.copy(fontSize = 21.sp, color = fg))
                                if (level != null) {
                                    Spacer(Modifier.height(6.dp))
                                    Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(if (on) Color(0x33000000) else Color(0x33FFFFFF))) {
                                        Box(Modifier.fillMaxWidth(if (muted) 0f else level / 100f).fillMaxHeight().background(if (on) Color.Black else accent))
                                    }
                                }
                            }
                            Spacer(Modifier.width(14.dp))
                            Text(value, style = osdText.copy(fontSize = 20.sp, color = fg))
                        }
                    }
                    MixRow(0, Icons.Rounded.Movie, "Video", vidVol, vidMute, if (vidMute) "Muted" else "$vidVol%")
                    MixRow(1, Icons.Rounded.Input, "HDMI", hdmiVol, hdmiMute, if (hdmiMute) "Muted" else "$hdmiVol%")
                    MixRow(2, Icons.Rounded.PictureInPictureAlt, "Corner", null, false, Pip.CORNERS[pipCorner])
                    Text("▲ ▼  choose     ◀ ▶  level     OK  mute     Back  done", style = osdText.copy(fontSize = 18.sp, color = Color(0xB3FFFFFF)))
                }
            }
            Column(Modifier.align(align).padding(48.dp).fillMaxWidth(0.3f), horizontalAlignment = if (left) Alignment.Start else Alignment.End) {
                if (!top) { SoundMenu(); if (!pipMenu) Hints() }
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(24.dp)).background(Color.Black)) {
                    AndroidView(factory = { c ->
                        (android.view.LayoutInflater.from(c).inflate(R.layout.pane_player, null) as PlayerView).apply {
                            useController = false
                            player = this@PlayerActivity.player
                        }.also { videoView = it }
                    }, onRelease = { it.player = null }, modifier = Modifier.fillMaxSize())
                    androidx.compose.animation.AnimatedVisibility(hud, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxSize()) {
                            if (title.isNotBlank()) Text(title, style = osdText.copy(fontSize = 22.sp), maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent)))
                                    .padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 24.dp))
                            Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, tint = Color.White,
                                modifier = Modifier.align(Alignment.Center).size(76.dp).clip(RoundedCornerShape(50)).background(Color(0x88000000)).padding(12.dp))
                            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()
                                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000)))).padding(start = 18.dp, end = 18.dp, top = 22.dp, bottom = 12.dp)) {
                                Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Color(0x4DFFFFFF))) {
                                    val f = if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f
                                    Box(Modifier.fillMaxWidth(f).fillMaxHeight().background(accent))
                                }
                                Spacer(Modifier.height(8.dp))
                                Text(if (dur > 0) "${fmt(pos)} / ${fmt(dur)}" else fmt(pos), style = osdText.copy(fontSize = 20.sp, color = Color(0xD9FFFFFF)))
                            }
                        }
                    }
                    seekFlash?.let { s ->
                        Text(s, style = osdText.copy(fontSize = 32.sp, fontWeight = FontWeight.Medium), modifier = Modifier.align(Alignment.Center)
                            .clip(RoundedCornerShape(14.dp)).background(Color(0x99000000)).padding(horizontal = 22.dp, vertical = 10.dp))
                    }
                }
                if (top) { if (!pipMenu) Hints(); SoundMenu() }
            }
        }
    }

    @Composable
    private fun PlayerScreen() {
        val ctx = androidx.compose.ui.platform.LocalContext.current
        var item by remember { mutableStateOf<Jellyfin.Item?>(null) }
        var adj by remember { mutableStateOf<Pair<Jellyfin.Item?, Jellyfin.Item?>>(null to null) }
        var fav by remember { mutableStateOf(false) }
        var pos by remember { mutableLongStateOf(0L) }
        var dur by remember { mutableLongStateOf(0L) }
        var buf by remember { mutableLongStateOf(0L) }
        var playing by remember { mutableStateOf(true) }
        var speed by remember { mutableFloatStateOf(settings.playerSpeed) }
        var trackDialog by remember { mutableStateOf<Int?>(null) } // C.TRACK_TYPE_AUDIO / TEXT, or -1 = settings
        var seekFocused by remember { mutableStateOf(false) }
        var thumbs by remember { mutableStateOf(true) }
        val playFocus = remember { FocusRequester() }
        val ccFocus = remember { FocusRequester() }
        val audioFocus = remember { FocusRequester() }
        val cogFocus = remember { FocusRequester() }
        val ytFocus = remember { FocusRequester() }
        var opener by remember { mutableStateOf<FocusRequester?>(null) }
        // When a menu closes, put focus back on the button that opened it.
        LaunchedEffect(trackDialog) {
            if (trackDialog == null) opener?.let { o -> delay(60); runCatching { o.requestFocus() }; opener = null }
        }

        var segments by remember { mutableStateOf<List<Jellyfin.Segment>>(emptyList()) }
        var details by remember { mutableStateOf<Jellyfin.Details?>(null) }
        LaunchedEffect(itemId) {
            val id = itemId
            adj = null to null; segments = emptyList(); details = null
            if (!jfMode) return@LaunchedEffect
            val io = kotlinx.coroutines.Dispatchers.IO
            val i = kotlinx.coroutines.withContext(io) { jf.item(id) }
            item = i; fav = i?.favorite == true
            if (i != null && i.id == itemId) publishMeta(i)
            // Intro / credits / recap ... from the server's Media Segments (Intro Skipper etc.).
            segments = kotlinx.coroutines.withContext(io) { jf.segments(id) }
            if (i?.type == "Episode") adj = kotlinx.coroutines.withContext(io) { runCatching { jf.adjacent(i) }.getOrDefault(null to null) }
            nextEpisode = adj.second; prevEpisode = adj.first
            // Neighbours known: Google Home's next/previous buttons light up.
            if (i != null && i.id == itemId && (adj.first != null || adj.second != null)) decoyLoad(i, player.currentPosition, adj.first, adj.second)
            if (i != null) details = kotlinx.coroutines.withContext(io) { runCatching { jf.details(i) }.getOrNull() }
        }
        // Wall clock for the header clock and "Ends at": ticks on each new second, so
        // neither waits for something else on screen to change before it updates.
        val now by produceState(System.currentTimeMillis()) {
            while (true) { delay(1000 - System.currentTimeMillis() % 1000 + 5); value = System.currentTimeMillis() }
        }
        // Progress ticker + report to Jellyfin every 10 s; sleep timer.
        LaunchedEffect(Unit) {
            var n = 0
            while (true) {
                // While quick settings / the app switcher are up the controls are hidden: don't
                // rebuild the player screen twice a second under their animation.
                if (PlayerRoom.room == PlayerRoom.FULL && !gliding) {
                    pos = player.currentPosition; dur = player.duration.coerceAtLeast(0); buf = player.bufferedPosition
                    playing = player.isPlaying
                }
                if (++n % 20 == 0 && !behind) reportWhere(!player.isPlaying)
                if (n % 60 == 0 && ytSignedIn && player.isPlaying) ytId?.let { id -> val ms = player.currentPosition; val ac = applicationContext; thread { YouTubePlugin.history(ac, id, ms) } }
                val sa = sleepAtMs
                if ((sa > 0 && System.currentTimeMillis() >= sa) || (sa == -1L && player.duration > 0 && player.duration - player.currentPosition < 1500)) { player.pause(); finish() }
                delay(500)
            }
        }
        // Auto-hide the OSD after 4 s without input while playing
        LaunchedEffect(osd, lastInput, playing) {
            if (osd && playing && trackDialog == null) { delay(4000); if (System.currentTimeMillis() - lastInput >= 3900) osd = false }
        }
        LaunchedEffect(seekFlashAt) { if (seekFlash != null) { delay(900); seekFlash = null } }
        LaunchedEffect(osd) { if (osd) { delay(50); runCatching { playFocus.requestFocus() } } }

        // Up Next, as the Jellyfin web player does it: once, the last 30 s (35 s from 40 min,
        // 40 s from 50 min) of episodes of 10 min or more, if 20 s or more are left; or when
        // credits that run to the very end start (credits with more episode after them
        // don't count: the countdown would run on through the rest of the episode).
        // It counts down to the end, and at 0 the next episode starts.
        val nextUp = adj.second
        val outro = segments.firstOrNull { it.type == "Outro" }
        val creditsAtEnd = outro?.takeIf { dur > 0 && it.startMs < dur && it.endMs >= dur - 5000 }?.startMs
        val lastSecs = when { dur >= 50 * 60_000 -> 40_000L; dur >= 40 * 60_000 -> 35_000L; else -> 30_000L }
        val showAtMs = minOf(dur - lastSecs, creditsAtEnd ?: Long.MAX_VALUE)
        var upNextOn by remember(itemId) { mutableStateOf(false) }
        val eligible = nextUp != null && repeat != 1 && sleepAtMs != -1L && dur >= 10 * 60_000
        LaunchedEffect(pos, eligible, showAtMs) {
            when {
                !eligible -> upNextOn = false
                // Seeked back before it: it can come again.
                upNextOn && pos < showAtMs - 2000 -> upNextOn = false
                !upNextOn && pos >= showAtMs && (dur - pos >= 20_000 || creditsAtEnd != null && pos >= creditsAtEnd) -> upNextOn = true
            }
        }
        val upNext = upNextOn && eligible && !upNextHidden && pos < dur
        LaunchedEffect(upNext) { upNextShown = upNext; if (upNext) osd = false }
        // At 0 the next one starts; not left waiting for the player to report the end
        // (a stream's last seconds can run past its listed length).
        LaunchedEffect(upNext, pos) {
            if (upNext && nextUp != null && dur > 0 && (dur - pos) / speed < 600) { Log.i(TAG, "up next: countdown done"); switchTo(nextUp) }
        }

        // Skip button (web player's "Skip Intro"): shown for 8 s when a segment starts,
        // and whenever the controls are up. Credits with a next episode get Up Next instead.
        val seg = if (!jfMode) ytSegments.firstOrNull { pos >= it.startMs && pos < it.endMs - 500 }
            else segments.firstOrNull { it.type != "Outro" && pos >= it.startMs && pos < it.endMs - 1000 }
                ?: segments.firstOrNull { it.type == "Outro" && (nextUp == null || upNextHidden) && pos >= it.startMs && pos < it.endMs - 1000 && it.endMs < dur - 5000 }
        var segSince by remember { mutableLongStateOf(0L) }
        LaunchedEffect(seg) { segSince = System.currentTimeMillis(); if (seg != null) Log.i(TAG, "segment ${seg.type} ${seg.startMs}-${seg.endMs}") }
        // YouTube SponsorBlock: skip straight past the segment.
        // (Each category: skipped straight away, a Skip button, or off: Settings › YouTube or the ⋮ menu.)
        LaunchedEffect(seg) { if (!jfMode && seg != null && settings.ytSbAction(seg.type.lowercase()) == SB_AUTO) { Log.i(TAG, "sponsor skip ${seg.type} -> ${seg.endMs}"); player.seekTo(seg.endMs) } }
        val skipVisible = seg != null && !upNext && trackDialog == null && (osd || System.currentTimeMillis() - segSince < 8000)
        LaunchedEffect(skipVisible) { skipShown = skipVisible }

        BackHandler {
            when {
                upNext && trackDialog == null -> upNextHidden = true
                trackDialog != null -> trackDialog = null
                osd -> osd = false
                else -> stepBack()
            }
        }

        val chapters = if (jfMode) item?.chapters.orEmpty() else ytChapters
        var ytPanel by remember { mutableStateOf(false) }
        SideEffect { overlayUp = ytPanel || trackDialog != null }
        // Quick settings / app switcher up: shrink the picture into the space they leave.
        // Animated straight on the view's scale and position each frame (no recomposition,
        // no relayout, so the video surface keeps its size and just moves).
        // The room is watched from a coroutine (not read while composing), so an overlay
        // claiming it doesn't rebuild the player screen.
        var pv by remember { mutableStateOf<PlayerView?>(null) }
        val cur = remember { FloatArray(4) }
        LaunchedEffect(pv) {
            val v = pv ?: return@LaunchedEffect
            androidx.compose.runtime.snapshotFlow { PlayerRoom.room }.collectLatest { room ->
                if (room != PlayerRoom.FULL && osd) osd = false
                val from = cur.copyOf(); val to = floatArrayOf(room.l, room.t, room.r, room.b)
                if (from.contentEquals(to)) return@collectLatest
                gliding = true
                try {
                    androidx.compose.animation.core.Animatable(0f).animateTo(1f,
                        tween(Entrance.GLIDE_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing)) {
                        for (k in 0..3) cur[k] = from[k] + (to[k] - from[k]) * value
                        fitInto(v, cur)
                    }
                } finally { gliding = false }
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(factory = { c ->
                // In a pane: a TextureView (the hardware video plane is the HDMI pane's).
                (if (pane != null) android.view.LayoutInflater.from(c).inflate(R.layout.pane_player, null) as PlayerView else PlayerView(c)).apply {
                useController = false
                player = this@PlayerActivity.player
            }.also { pv = it; videoView = it } }, update = { v ->
                v.resizeMode = if (trueAspect != null) AspectRatioFrameLayout.RESIZE_MODE_FILL
                    else if (portrait) AspectRatioFrameLayout.RESIZE_MODE_FIT else when (aspect) { 1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM; 2 -> AspectRatioFrameLayout.RESIZE_MODE_FILL; else -> AspectRatioFrameLayout.RESIZE_MODE_FIT }
            }, modifier = trueAspect?.let { Modifier.fillMaxHeight().aspectRatio(it).align(Alignment.Center) } ?: Modifier.fillMaxSize())
            if (showInfo) PlaybackInfo(item, Modifier.align(Alignment.TopStart).padding(start = 40.dp, top = 150.dp))
            if (shortsMode) ShortsOverlay(pos, dur, maxHeight)
            AnimatedVisibility(about && !osd, modifier = Modifier.align(Alignment.CenterEnd),
                enter = androidx.compose.animation.slideInHorizontally { it } + fadeIn(), exit = androidx.compose.animation.slideOutHorizontally { it } + fadeOut()) {
                AboutPanel(item, details, dur - pos)
            }

            seekFlash?.let { s ->
                Text(s, style = TextStyle(color = Color.White, fontSize = 48.sp, fontWeight = FontWeight.Medium),
                    modifier = Modifier.align(Alignment.Center).clip(RoundedCornerShape(12.dp)).background(Color(0x99000000)).padding(horizontal = 32.dp, vertical = 16.dp))
            }

            AnimatedVisibility(osd, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize()) {
                    // Header: back arrow + "Series - S1:E1 - Name (year)", like .videoOsdHeader
                    // Solid-to-clear scrim so white text stays readable over bright video.
                    Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(0f to Color(0xE6000000), 0.55f to Color(0x99000000), 1f to Color.Transparent))
                        .padding(start = 40.dp, end = 40.dp, top = 28.dp, bottom = 90.dp), verticalAlignment = Alignment.CenterVertically) {
                        // No on-screen back arrow: the remote has a Back button, and focus
                        // landing on the arrow after closing a menu made OK leave the video.
                        Column(Modifier.weight(1f)) {
                            val it1 = item
                            if (it1 != null) {
                                // The title's logo when the server has one, else the text title.
                                val logo = jf.logoUrl(it1)
                                var noLogo by remember(logo) { mutableStateOf(logo == null) }
                                if (!noLogo) Row(verticalAlignment = Alignment.CenterVertically) {
                                    coil.compose.AsyncImage(model = coil.request.ImageRequest.Builder(ctx).data(logo).size(500, 200).build(),
                                        contentDescription = it1.title, contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                                        alignment = Alignment.CenterStart, onError = { noLogo = true },
                                        modifier = Modifier.height(72.dp).widthIn(max = 360.dp))
                                    val ep = episodePart(it1)
                                    if (ep != null) { Spacer(Modifier.width(22.dp)); Text(ep, style = osdText.copy(fontSize = 30.sp), maxLines = 1,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) }
                                } else Text(titleLine(it1), style = osdText.copy(fontSize = 34.sp), maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                Spacer(Modifier.height(8.dp))
                                online.ghostnode.tvlauncher.ui.MetaLine(details, it1, size = 0.85f)
                            } else yt?.let { y ->
                                Text(ytTitle.ifBlank { y.optString("title") }.ifBlank { "YouTube" }, style = osdText.copy(fontSize = 34.sp), maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                Spacer(Modifier.height(8.dp))
                                Text(listOfNotNull(ytAuthor.ifBlank { y.optString("author") }.ifBlank { null }, if (y.optBoolean("live")) "Live" else null).joinToString(" · "),
                                    style = osdText.copy(fontSize = 24.sp, color = Color(0xCCFFFFFF)), maxLines = 1)
                            }
                        }
                        val clock = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(now))
                        Text(clock, style = osdText.copy(color = Color(0xCCFFFFFF)))
                    }
                    // Bottom: gradient from rgba(0,0,0,.8) to clear at 50%, like .videoOsdBottom
                    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .background(Brush.verticalGradient(0f to Color.Transparent, 0.4f to Color(0xA6000000), 1f to Color(0xE6000000)))
                        .padding(start = 40.dp, end = 40.dp, top = 140.dp, bottom = 28.dp)) {
                        // Trickplay thumbnail over the seek position while the bar is focused
                        val it0 = item
                        if (seekFocused && thumbs && it0?.trickplay != null && dur > 0) {
                            BoxWithConstraints(Modifier.fillMaxWidth().height(200.dp)) {
                                val w = 356.dp
                                val x = (maxWidth - w) * (pos.toFloat() / dur).coerceIn(0f, 1f)
                                Column(Modifier.offset(x = x).width(w), horizontalAlignment = Alignment.CenterHorizontally) {
                                    TrickThumb(it0, pos, Modifier.width(w).height(200.dp - 40.dp))
                                    val ch = chapters.lastOrNull { c -> c.startMs <= pos }
                                    Text(listOfNotNull(ch?.name, fmt(pos)).joinToString(" · "), style = osdText, maxLines = 1)
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                        }
                        // Time left, slider, remaining time right ("-30:56")
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(fmt(pos), style = osdText, modifier = Modifier.widthIn(min = 110.dp))
                            Spacer(Modifier.width(14.dp))
                            SeekBar(pos, buf, dur, chapters, Modifier.weight(1f), onFocus = { seekFocused = it }) { ms -> player.seekTo(ms) }
                            Spacer(Modifier.width(14.dp))
                            Text("-" + fmt((dur - pos).coerceAtLeast(0)), style = osdText, modifier = Modifier.widthIn(min = 110.dp),
                                textAlign = androidx.compose.ui.text.style.TextAlign.End)
                        }
                        Spacer(Modifier.height(14.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val (prev, next) = adj
                            if (prev != null) OsdButton(Icons.Rounded.SkipPrevious, "Previous episode") { playOther(prev) }
                            if (chapters.size > 1) OsdButton(Icons.Rounded.FirstPage, "Previous chapter") {
                                val c = chapters.lastOrNull { it.startMs < pos - 3000 }; player.seekTo(c?.startMs ?: 0)
                            }
                            OsdButton(Icons.Rounded.FastRewind, "Rewind") { seekBy(-10_000) }
                            Box(Modifier.focusRequester(playFocus)) {
                                OsdButton(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play/pause", big = true) { togglePlay() }
                            }
                            OsdButton(Icons.Rounded.FastForward, "Fast forward") { seekBy(30_000) }
                            if (chapters.size > 1) OsdButton(Icons.Rounded.LastPage, "Next chapter") {
                                chapters.firstOrNull { it.startMs > pos + 1000 }?.let { player.seekTo(it.startMs) }
                            }
                            if (next != null) OsdButton(Icons.Rounded.SkipNext, "Next episode") { playOther(next) }
                            Spacer(Modifier.width(18.dp))
                            val ends = if (dur > 0) SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(now + ((dur - pos) / speed).toLong())) else ""
                            if (ends.isNotBlank()) Text("Ends at $ends", style = osdText.copy(color = Color(0xB3FFFFFF)))
                            Spacer(Modifier.weight(1f))
                            val sa = sleepAtMs
                            val sleepLabel = when { sa == -1L -> "End"; sa > 0 -> "${((sa - System.currentTimeMillis()) / 60_000 + 1).coerceAtLeast(1)}m"; else -> null }
                            OsdButton(if (sa != 0L) Icons.Rounded.Bedtime else Icons.Rounded.BedtimeOff, "Sleep timer", badge = sleepLabel) {
                                    // Off → 15 → 30 → 60 → 90 min → end of this video → off
                                    val steps = listOf(15, 30, 60, 90)
                                    val left = if (sa > 0) ((sa - System.currentTimeMillis()) / 60_000).toInt() else -1
                                    sleepAtMs = when {
                                        sa == -1L -> 0L
                                        sa == 0L -> System.currentTimeMillis() + 15 * 60_000L
                                        else -> steps.firstOrNull { it > left + 1 }?.let { System.currentTimeMillis() + it * 60_000L } ?: -1L
                                    }
                            }
                            if (jfMode) OsdButton(if (fav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, "Add to favorites", tint = if (fav) accent else Color.White) {
                                val f = !fav; fav = f; thread { jf.setFavorite(itemId, f) }
                            }
                            if (item?.trickplay != null) OsdButton(if (thumbs) Icons.Rounded.Image else Icons.Rounded.HideImage, "Episode preview") { thumbs = !thumbs }
                            Box(Modifier.focusRequester(ccFocus)) { OsdButton(Icons.Rounded.ClosedCaption, "Subtitles") { opener = ccFocus; trackDialog = C.TRACK_TYPE_TEXT } }
                            Box(Modifier.focusRequester(audioFocus)) { OsdButton(Icons.Rounded.Audiotrack, "Audio") { opener = audioFocus; trackDialog = C.TRACK_TYPE_AUDIO } }
                            if (shortsMode) OsdButton(if (shortsAuto) Icons.Rounded.SwipeUp else Icons.Rounded.Repeat,
                                if (shortsAuto) "Autoplay Shorts · On" else "Autoplay Shorts · Off", tint = if (shortsAuto) accent else Color.White) { toggleShortsAuto() }
                            else if (ytId != null) OsdButton(if (ytAutoplay) Icons.Rounded.PlayCircle else Icons.Rounded.PauseCircleOutline,
                                if (ytAutoplay) "Autoplay is on" else "Autoplay is off", tint = if (ytAutoplay) accent else Color.White) {
                                ytAutoplay = !ytAutoplay; settings.ytAutoplay = ytAutoplay
                            }
                            if (ytId != null && !shortsMode && (ytRows?.length() ?: 0) > 0) OsdButton(Icons.Rounded.VideoLibrary, "More videos") { ytPanel = true }
                            if (ytId != null) Box(Modifier.focusRequester(ytFocus)) { OsdButton(Icons.Rounded.MoreVert, "YouTube") { opener = ytFocus; trackDialog = -2 } }
                            // Picture in picture: this video small over an HDMI input (not in Multiview).
                            if (pipAllowed()) OsdButton(Icons.Rounded.PictureInPictureAlt, "Picture on picture") { askPip() }
                            Box(Modifier.focusRequester(cogFocus)) { OsdButton(Icons.Rounded.Settings, "Settings") { opener = cogFocus; trackDialog = -1 } }
                        }
                    }
                }
            }

            if (skipVisible && seg != null) SkipButton(seg, osd, Modifier.align(Alignment.BottomEnd).padding(end = 60.dp, bottom = if (osd) 230.dp else 70.dp)) {
                Log.i(TAG, "skip ${seg.type} to ${seg.endMs}")
                player.seekTo(seg.endMs)
            }
            val yn = ytNext
            if (ytEnded && yn != null && trackDialog == null && !ytPanel && !shortsMode)
                YtUpNextCard(yn, Modifier.align(Alignment.BottomEnd).padding(end = 60.dp, bottom = 60.dp),
                    onPlay = { Log.i(TAG, "autoplay: playing ${yn.optString("id")}"); playYtVideo(yn.optString("id")) },
                    onCancel = { ytEnded = false; Log.i(TAG, "autoplay: cancelled"); osd = true })
            if (upNext && nextUp != null && trackDialog == null)
                UpNextCard(nextUp, ((dur - pos) / speed / 1000).toLong().coerceAtLeast(0), Modifier.align(Alignment.BottomEnd).padding(end = 60.dp, bottom = if (osd) 230.dp else 60.dp),
                    onPlay = { switchTo(nextUp) }, onHide = { upNextHidden = true })

            trackDialog?.let { type ->
                if (type == -1) SettingsMenu(speed, onSpeed = { sp -> speed = sp; settings.playerSpeed = sp; player.setPlaybackSpeed(sp) }) { trackDialog = null }
                else if (type == -2) YtMenu(onMore = { ytPanel = true }) { trackDialog = null }
                else TrackPicker(type) { trackDialog = null }
            }

            if (ytPanel) {
                BackHandler { ytPanel = false }
                YtMorePanel(ytRows) { vid -> ytPanel = false; playYtVideo(vid) }
            }
        }
    }

    /** "Up Next" card, like the Jellyfin web player's: picture, episode, countdown, Start now / Hide. */
    @Composable
    private fun UpNextCard(next: Jellyfin.Item, secondsLeft: Long, modifier: Modifier, onPlay: () -> Unit, onHide: () -> Unit) {
        val ctx = androidx.compose.ui.platform.LocalContext.current
        val startFocus = remember { FocusRequester() }
        LaunchedEffect(Unit) { delay(120); runCatching { startFocus.requestFocus() } }
        Row(modifier.width(900.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xE6101010)).padding(22.dp),
            verticalAlignment = Alignment.CenterVertically) {
            coil.compose.AsyncImage(model = coil.request.ImageRequest.Builder(ctx).data(jf.cardUrl(next)).size(400, 225).build(),
                contentDescription = null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.size(320.dp, 180.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF222222)))
            Spacer(Modifier.width(26.dp))
            Column(Modifier.weight(1f)) {
                Text("Up Next", style = osdText.copy(fontSize = 22.sp, color = Color(0xB3FFFFFF)))
                Spacer(Modifier.height(4.dp))
                val ep = if (next.season != null && next.episode != null) "S${next.season}:E${next.episode} - " else ""
                Text(ep + next.name, style = osdText.copy(fontSize = 30.sp, fontWeight = FontWeight.Medium), maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Spacer(Modifier.height(6.dp))
                Text("Next episode playing in $secondsLeft second" + (if (secondsLeft == 1L) "" else "s"), style = osdText.copy(fontSize = 22.sp, color = Color(0xCCFFFFFF)))
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    UpNextButton("Start Now", Modifier.focusRequester(startFocus), onPlay)
                    UpNextButton("Hide", Modifier, onHide)
                }
            }
        }
    }

    /**
     * Shorts around the tall picture: the swipe slide-in (the next Short's still slides up from
     * below, or down from above, and stays until its first frame), title, channel and likes on
     * the right, a thin progress line under the picture, and the Up/Down hint.
     */
    @Composable
    private fun BoxWithConstraintsScope.ShortsOverlay(pos: Long, dur: Long, h: androidx.compose.ui.unit.Dp) {
        val ctx = androidx.compose.ui.platform.LocalContext.current
        val w = h * 9f / 16f
        val v = shorts.getOrNull(shortsAt) ?: return
        val slide = remember { androidx.compose.animation.core.Animatable(0f) }
        LaunchedEffect(shortsAt) {
            if (shortDir != 0) { slide.snapTo(shortDir.toFloat()); slide.animateTo(0f, tween(320, easing = androidx.compose.animation.core.FastOutSlowInEasing)) }
        }
        val hPx = with(androidx.compose.ui.platform.LocalDensity.current) { h.toPx() }
        if (!shortFrame || slide.value != 0f) Box(Modifier.align(Alignment.Center).size(w, h)
            .graphicsLayer { translationY = slide.value * hPx }.background(Color.Black)) {
            coil.compose.AsyncImage(model = coil.request.ImageRequest.Builder(ctx).data("https://i.ytimg.com/vi/${v.optString("id")}/oar2.jpg").size(540, 960).build(),
                contentDescription = null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        // Progress, under the picture (Shorts show no seek bar).
        if (dur > 0) Box(Modifier.align(Alignment.BottomCenter).width(w).height(4.dp).background(Color(0x55FFFFFF))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth((pos.toFloat() / dur).coerceIn(0f, 1f)).background(Color(0xFFFF0033)))
        }
        if (osd) return
        Column(Modifier.align(Alignment.BottomStart).padding(start = (maxWidth + w) / 2 + 40.dp, bottom = 80.dp).width(520.dp)) {
            Text((ytTitle.ifBlank { v.optString("title") }), style = osdText.copy(fontSize = 28.sp, fontWeight = FontWeight.Medium), maxLines = 3,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            (ytAuthor.ifBlank { v.optString("author") }).takeIf { it.isNotBlank() && it != "null" }?.let {
                Spacer(Modifier.height(8.dp)); Text("@$it".replace("@@", "@"), style = osdText.copy(fontSize = 22.sp, color = Color(0xCCFFFFFF)), maxLines = 1)
            }
            Spacer(Modifier.height(14.dp))
            Text(buildString {
                if (ytLike == 1) append("Liked  ·  ")
                if (ytSubscribed) append("Subscribed  ·  ")
                append(if (shortsAuto) "Autoplay Shorts on" else "Repeats")
            }, style = osdText.copy(fontSize = 20.sp, color = Color(0x99FFFFFF)))
        }
        Column(Modifier.align(Alignment.CenterEnd).padding(end = 60.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Rounded.KeyboardArrowUp, null, tint = if (shortsAt > 0) Color.White else Color(0x44FFFFFF), modifier = Modifier.size(48.dp))
            Text("${shortsAt + 1}", style = osdText.copy(fontSize = 20.sp, color = Color(0xCCFFFFFF)))
            Icon(Icons.Rounded.KeyboardArrowDown, null, tint = Color.White, modifier = Modifier.size(48.dp))
            Spacer(Modifier.height(6.dp))
            Text("OK pause · ⋮ more", style = osdText.copy(fontSize = 16.sp, color = Color(0x88FFFFFF)))
        }
    }

    /** YouTube's "Up next": the next pick with an 8-second countdown; OK plays it now, Back/Cancel stops (this video only). */
    @Composable
    private fun YtUpNextCard(next: org.json.JSONObject, modifier: Modifier, onPlay: () -> Unit, onCancel: () -> Unit) {
        val ctx = androidx.compose.ui.platform.LocalContext.current
        val startFocus = remember { FocusRequester() }
        var left by remember(next) { mutableStateOf(8) }
        LaunchedEffect(next) { delay(120); runCatching { startFocus.requestFocus() } }
        LaunchedEffect(next) { while (left > 0) { delay(1000); left-- }; onPlay() }
        BackHandler { onCancel() }
        Row(modifier.width(900.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xE6101010)).padding(22.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(320.dp, 180.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF222222))) {
                coil.compose.AsyncImage(model = coil.request.ImageRequest.Builder(ctx).data("https://i.ytimg.com/vi/${next.optString("id")}/hqdefault.jpg").size(480, 270).build(),
                    contentDescription = null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize())
                // The countdown ring fills as the 8 s run out, like YouTube's.
                androidx.compose.material3.CircularProgressIndicator(progress = { (8 - left) / 8f }, color = Color.White, trackColor = Color(0x55FFFFFF),
                    strokeWidth = 5.dp, modifier = Modifier.align(Alignment.Center).size(72.dp))
                Text("$left", style = osdText.copy(fontSize = 28.sp, fontWeight = FontWeight.Medium), modifier = Modifier.align(Alignment.Center))
            }
            Spacer(Modifier.width(26.dp))
            Column(Modifier.weight(1f)) {
                Text("Up next in $left", style = osdText.copy(fontSize = 22.sp, color = Color(0xB3FFFFFF)))
                Spacer(Modifier.height(4.dp))
                Text(next.optString("title"), style = osdText.copy(fontSize = 30.sp, fontWeight = FontWeight.Medium), maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                next.optString("author").takeIf { it.isNotBlank() && it != "null" }?.let {
                    Spacer(Modifier.height(4.dp)); Text(it, style = osdText.copy(fontSize = 22.sp, color = Color(0xCCFFFFFF)), maxLines = 1)
                }
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    UpNextButton("Play Now", Modifier.focusRequester(startFocus), onPlay)
                    UpNextButton("Cancel", Modifier, onCancel)
                }
            }
        }
    }

    @Composable
    private fun UpNextButton(label: String, modifier: Modifier, onClick: () -> Unit) {
        var focused by remember { mutableStateOf(false) }
        Box(modifier.clip(RoundedCornerShape(50)).background(if (focused) accent else Color(0x33FFFFFF))
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = null, indication = null, onClick = onClick)
            .padding(horizontal = 30.dp, vertical = 12.dp)) {
            Text(label, style = osdText.copy(fontSize = 24.sp))
        }
    }

    /** "S1:E2 - Name" for an episode (shown next to the show's logo). */
    private fun episodePart(i: Jellyfin.Item): String? = if (i.type != "Episode") null
        else listOfNotNull(if (i.season != null && i.episode != null) "S${i.season}:E${i.episode}" else null, i.name).joinToString(" - ")

    @Composable
    private fun SkipButton(seg: Jellyfin.Segment, osdUp: Boolean, modifier: Modifier, onClick: () -> Unit) {
        val label = when (seg.type) { "Intro" -> "Skip Intro"; "Outro" -> if (jfMode) "Skip Credits" else "Skip Ending"; "Recap" -> "Skip Recap"; "Preview" -> "Skip Preview"; "Commercial" -> "Skip Ad"
            "Sponsor" -> "Skip Sponsor"; "Selfpromo" -> "Skip Self-promo"; "Interaction" -> "Skip Reminder"; "Music_offtopic" -> "Skip Non-music"; "Filler" -> "Skip Filler"; else -> "Skip" }
        val focus = remember { FocusRequester() }
        var focused by remember { mutableStateOf(false) }
        LaunchedEffect(seg) { if (!osdUp) { delay(80); runCatching { focus.requestFocus() } } }
        Row(modifier.focusRequester(focus).clip(RoundedCornerShape(50)).background(if (focused) accent else Color(0xCC202020))
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = null, indication = null, onClick = onClick)
            .padding(horizontal = 30.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = osdText.copy(fontSize = 26.sp, fontWeight = FontWeight.Medium))
            Spacer(Modifier.width(8.dp))
            Icon(Icons.Rounded.SkipNext, null, tint = Color.White, modifier = Modifier.size(30.dp))
        }
    }

    private fun titleLine(i: Jellyfin.Item): String = when {
        i.type == "Episode" && i.seriesName != null ->
            listOfNotNull(i.seriesName, if (i.season != null && i.episode != null) "S${i.season}:E${i.episode}" else null, i.name).joinToString(" - ")
        else -> i.name + (i.year?.let { " ($it)" } ?: "")
    }

    private val osdText = TextStyle(color = Color.White, fontSize = 26.sp,
        shadow = androidx.compose.ui.graphics.Shadow(Color(0xCC000000), androidx.compose.ui.geometry.Offset(0f, 2f), 6f))

    private fun fmt(ms: Long): String {
        val s = ms / 1000; val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }

    @Composable
    private fun OsdButton(icon: ImageVector, desc: String, big: Boolean = false, tint: Color = Color.White, badge: String? = null, onClick: () -> Unit) {
        var focused by remember { mutableStateOf(false) }
        val size = if (big) 84.dp else 68.dp
        Box(Modifier.padding(horizontal = 4.dp).size(size).clip(CircleShape)
            .background(if (focused) accent else Color.Transparent)
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = null, indication = null) { lastInput = System.currentTimeMillis(); onClick() },
            contentAlignment = Alignment.Center) {
            Icon(icon, desc, tint = if (focused) Color.White else tint, modifier = Modifier.size(if (big) 56.dp else 38.dp)
                .then(if (badge != null) Modifier.offset(y = (-6).dp) else Modifier))
            // Small label under the icon (sleep timer minutes): accent normally, white on the accent highlight.
            if (badge != null) Text(badge, style = TextStyle(color = if (focused) Color.White else accent, fontSize = 15.sp, fontWeight = FontWeight.Bold),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp))
        }
    }

    /** Jellyfin trickplay frame for [posMs]: crops one tile out of the sprite sheet. */
    @Composable
    private fun TrickThumb(item: Jellyfin.Item, posMs: Long, modifier: Modifier) {
        val ctx = androidx.compose.ui.platform.LocalContext.current
        val t = item.trickplay ?: return
        val per = t.tileW * t.tileH
        val frame = ((posMs / t.intervalMs).toInt()).coerceIn(0, (t.count - 1).coerceAtLeast(0))
        val sheetNo = frame / per
        var sheet by remember { mutableStateOf<Pair<Int, androidx.compose.ui.graphics.ImageBitmap>?>(null) }
        LaunchedEffect(sheetNo) {
            val url = jf.trickplaySheetUrl(item, sheetNo) ?: return@LaunchedEffect
            val res = ctx.imageLoaderShared().execute(coil.request.ImageRequest.Builder(ctx).data(url).allowHardware(false).build())
            ((res as? coil.request.SuccessResult)?.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap?.asImageBitmap()?.let { sheet = sheetNo to it }
        }
        Box(modifier.clip(RoundedCornerShape(8.dp)).background(Color.Black)) {
            val sh = sheet ?: return@Box
            val f = frame % per
            androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                drawImage(sh.second, srcOffset = androidx.compose.ui.unit.IntOffset((f % t.tileW) * t.width, (f / t.tileW) * t.height),
                    srcSize = androidx.compose.ui.unit.IntSize(t.width, t.height),
                    dstSize = androidx.compose.ui.unit.IntSize(size.width.toInt(), size.height.toInt()))
            }
        }
    }

    private fun Context.imageLoaderShared() = coil.Coil.imageLoader(this)

    @Composable
    private fun SeekBar(pos: Long, buf: Long, dur: Long, chapters: List<Jellyfin.Chapter>, modifier: Modifier, onFocus: (Boolean) -> Unit, onSeek: (Long) -> Unit) {
        var focused by remember { mutableStateOf(false) }
        val frac = if (dur > 0) pos.toFloat() / dur else 0f
        val bfrac = if (dur > 0) buf.toFloat() / dur else 0f
        BoxWithConstraints(modifier.height(36.dp).onFocusChanged { focused = it.isFocused; onFocus(it.isFocused) }
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                lastInput = System.currentTimeMillis()
                when (e.key) {
                    Key.DirectionLeft -> { onSeek((pos - 10_000).coerceAtLeast(0)); true }
                    Key.DirectionRight -> { onSeek((pos + 30_000).coerceAtMost(dur)); true }
                    else -> false
                }
            }.focusable(), contentAlignment = Alignment.CenterStart) {
            val h = if (focused) 10.dp else 6.dp
            // Track rgba(255,255,255,.4), buffered lighter, progress in the theme colour
            Box(Modifier.fillMaxWidth().height(h).clip(RoundedCornerShape(5.dp)).background(Color(0x66FFFFFF)))
            Box(Modifier.fillMaxWidth(bfrac.coerceIn(0f, 1f)).height(h).clip(RoundedCornerShape(5.dp)).background(Color(0x40FFFFFF)))
            Box(Modifier.fillMaxWidth(frac.coerceIn(0f, 1f)).height(h).clip(RoundedCornerShape(5.dp)).background(accent))
            // Chapter markers
            if (dur > 0) chapters.filter { it.startMs > 0 }.forEach { c ->
                Box(Modifier.offset(x = maxWidth * (c.startMs.toFloat() / dur).coerceIn(0f, 1f)).width(3.dp).height(h + 6.dp).background(Color(0xCCFFFFFF)))
            }
            Box(Modifier.offset(x = maxWidth * frac.coerceIn(0f, 1f) - (if (focused) 13.dp else 9.dp))
                .size(if (focused) 26.dp else 18.dp).clip(CircleShape).background(if (focused) Color.White else accent))
        }
    }

    /** Same menu as the Jellyfin web player's settings cog. */
    /** The ⋮ YouTube menu (YouTube content only): quality, like/dislike, subscribe, SponsorBlock, more videos. */
    @Composable
    private fun YtMenu(onMore: () -> Unit, onDone: () -> Unit) {
        val id = ytId ?: return
        val c = applicationContext
        var sub by remember { mutableStateOf<String?>(null) }
        val first = remember { FocusRequester() }
        LaunchedEffect(sub) { delay(50); runCatching { first.requestFocus() } }
        BackHandler(enabled = sub != null) { sub = null }
        val heights = remember(sub) {
            player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
                .flatMap { g -> (0 until g.length).map { g.getTrackFormat(it).height } }.filter { it > 0 }.distinct().sortedDescending()
        }
        val playingH = player.videoSize.height
        fun qName(h: Int) = if (h <= 0) "Auto" else "${h}p"
        fun act(what: String, call: () -> org.json.JSONObject) = thread {
            val r = call(); r.optString("error").takeIf { it.isNotBlank() }?.let { e ->
                Log.w(TAG, "youtube $what: $e")
                online.ghostnode.tvlauncher.core.Notify.toast("YouTube: couldn't $what")
            }
        }
        val cats = SB_CATS
        Box(Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.CenterEnd) {
            LazyColumn(Modifier.width(560.dp).fillMaxHeight().background(Color(0xF0101010)).padding(28.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Text(sub ?: "YouTube", style = osdText.copy(fontSize = 30.sp)) }
                when (sub) {
                    null -> {
                        val rows = buildList {
                            if (shortsMode) add("Autoplay Shorts" to (if (shortsAuto) "On" else "Off: each Short repeats"))
                            else add("Autoplay" to (if (ytAutoplay) "On" else "Off"))
                            add("Quality" to (if (settings.ytQuality > 0) qName(settings.ytQuality) else "Auto" + (if (playingH > 0) " - ${playingH}p" else "")))
                            if (ytSignedIn) {
                                add("Like" to (if (ytLike == 1) "Liked" else ""))
                                add("Dislike" to (if (ytLike == 2) "Disliked" else ""))
                                if (ytChannelId.isNotBlank()) add((if (ytSubscribed) "Unsubscribe" else "Subscribe") to ytAuthor)
                            }
                            add("Skip Sponsors" to (if (settings.ytSkipSponsors) "On" else "Off"))
                            if (settings.ytSkipSponsors) add("Sponsor Categories" to "${settings.ytSponsorCats.split(',').count { it.isNotBlank() }} on")
                            if ((ytRows?.length() ?: 0) > 0) add("More videos" to "")
                            if (!ytSignedIn) add("Sign in for likes and subscribe" to "Settings › YouTube")
                        }
                        rows.forEachIndexed { i, (k, v) ->
                            item {
                                Box(if (i == 0) Modifier.focusRequester(first) else Modifier) {
                                    MenuRow(k, v) { when (k) {
                                        "Quality", "Sponsor Categories" -> sub = k
                                        "Like" -> { val on = ytLike != 1; ytLike = if (on) 1 else 0; act("like") { YouTubePlugin.rate(c, id, if (on) "like" else "unlike") }; onDone() }
                                        "Dislike" -> { val on = ytLike != 2; ytLike = if (on) 2 else 0; act("dislike") { YouTubePlugin.rate(c, id, if (on) "dislike" else "undislike") }; onDone() }
                                        "Subscribe", "Unsubscribe" -> { val on = !ytSubscribed; ytSubscribed = on; val ch = ytChannelId
                                            act(if (on) "subscribe" else "unsubscribe") { YouTubePlugin.subscribe(c, ch, on) }; onDone() }
                                        "Skip Sponsors" -> { settings.ytSkipSponsors = !settings.ytSkipSponsors; if (!settings.ytSkipSponsors) ytSegments = emptyList(); onDone() }
                                        "More videos" -> { onDone(); onMore() }
                                        "Autoplay Shorts" -> { toggleShortsAuto(); onDone() }
                                        "Autoplay" -> { ytAutoplay = !ytAutoplay; settings.ytAutoplay = ytAutoplay; onDone() }
                                        else -> onDone()
                                    } }
                                }
                            }
                        }
                    }
                    "Quality" -> (listOf(0) + heights).forEach { h -> item { Box(if (h == settings.ytQuality) Modifier.focusRequester(first) else Modifier) {
                        TrackRow(qName(h), h == settings.ytQuality) { settings.ytQuality = h; applyYtQuality(h); onDone() } } } }
                    "Sponsor Categories" -> cats.forEachIndexed { i, (key, label) -> item { Box(if (i == 0) Modifier.focusRequester(first) else Modifier) {
                        var a by remember { mutableIntStateOf(settings.ytSbAction(key)) }
                        TrackRow("$label: ${sbActionName(a)}", a != SB_OFF) {
                            a = sbNext(a); settings.setYtSbAction(key, a)
                            ytSegments = ytSegments.filter { s -> settings.ytSbAction(s.type.lowercase()) != SB_OFF }
                        } } } }
                }
            }
        }
    }

    /** "More videos": YouTube suggestions in a right-side flyout; picking one plays it. */
    @Composable
    private fun YtMorePanel(rows: org.json.JSONArray?, onPick: (String) -> Unit) {
        val ctx = androidx.compose.ui.platform.LocalContext.current
        val first = remember { FocusRequester() }
        LaunchedEffect(Unit) { delay(80); runCatching { first.requestFocus() } }
        Box(Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.CenterEnd) {
            LazyColumn(Modifier.width(600.dp).fillMaxHeight().background(Color(0xF0101010)).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item { Text("More videos", style = osdText.copy(fontSize = 30.sp)) }
                var idx = 0
                val n = rows?.length() ?: 0
                for (ri in 0 until n) {
                    val row = rows!!.optJSONObject(ri) ?: continue
                    val rt = row.optString("title")
                    val its = row.optJSONArray("items") ?: continue
                    if (rt.isNotBlank()) item { Text(rt, style = osdText.copy(fontSize = 20.sp, color = Color(0xB3FFFFFF)), modifier = Modifier.padding(top = 6.dp)) }
                    for (ii in 0 until its.length()) {
                        val it = its.optJSONObject(ii) ?: continue
                        val vid = it.optString("id"); if (vid.isBlank()) continue
                        val title = it.optString("title"); val author = it.optString("author")
                        val thumb = it.optString("thumb"); val durMs = it.optLong("durationMs")
                        val focusThis = idx == 0; idx++
                        item {
                            var focused by remember { mutableStateOf(false) }
                            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                .background(if (focused) accent else Color(0x18FFFFFF))
                                .let { if (focusThis) it.focusRequester(first) else it }
                                .onFocusChanged { focused = it.isFocused }
                                .clickable(interactionSource = null, indication = null) { onPick(vid) }
                                .padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(150.dp, 84.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF222222))) {
                                    if (thumb.isNotBlank()) coil.compose.AsyncImage(
                                        model = coil.request.ImageRequest.Builder(ctx).data(thumb).size(300, 168).build(),
                                        contentDescription = null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize())
                                    if (durMs > 0) Text(fmtDur(durMs), style = osdText.copy(fontSize = 14.sp),
                                        modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp).clip(RoundedCornerShape(3.dp)).background(Color(0xCC000000)).padding(horizontal = 4.dp))
                                }
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(title, style = osdText.copy(fontSize = 20.sp), maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                    if (author.isNotBlank()) { Spacer(Modifier.height(3.dp)); Text(author, style = osdText.copy(fontSize = 16.sp, color = Color(0xB3FFFFFF)), maxLines = 1) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun fmtDur(ms: Long): String {
        val s = ms / 1000; val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }

    /** "en (original)" -> "English (original)"; makes audio/subtitle rows read like YouTube's. */
    private fun prettyLang(lang: String?): String? {
        if (lang.isNullOrBlank()) return null
        val code = lang.substringBefore(" (").trim()
        val suffix = lang.substringAfter(" (", "").trim().removeSuffix(")").takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""
        val disp = runCatching { Locale.forLanguageTag(code.replace('_', '-')).getDisplayLanguage(Locale.getDefault()) }
            .getOrNull()?.takeIf { it.isNotBlank() && !it.equals(code, true) } ?: code
        return (disp + suffix).replaceFirstChar { it.uppercase() }
    }

    @Composable
    private fun SettingsMenu(speed: Float, onSpeed: (Float) -> Unit, onDone: () -> Unit) {
        var sub by remember { mutableStateOf<String?>(null) }
        val first = remember { FocusRequester() }
        LaunchedEffect(sub) { delay(50); runCatching { first.requestFocus() } }
        BackHandler(enabled = sub != null) { sub = null }
        val qualities = listOf(0 to "Auto", 8_000_000 to "8 Mbps", 6_000_000 to "6 Mbps", 4_000_000 to "4 Mbps", 3_000_000 to "3 Mbps",
            1_500_000 to "1.5 Mbps", 720_000 to "720 kbps", 420_000 to "420 kbps")
        val speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f, 3.5f, 4f)
        val aspects = listOf("Auto", "Zoom", "Stretch")
        val repeats = listOf("None", "Repeat one", "Repeat all")
        fun spd(f: Float) = if (f == f.toInt().toFloat()) "${f.toInt()}x" else "${f}x"
        val qLabel = if (quality == 0) "Auto - ${if (method == "DirectPlay") "Direct" else "Transcode"}" else qualities.first { it.first == quality }.second
        Box(Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.CenterEnd) {
            LazyColumn(Modifier.width(560.dp).fillMaxHeight().background(Color(0xF0101010)).padding(28.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Text(sub ?: "Settings", style = osdText.copy(fontSize = 30.sp)) }
                when (sub) {
                    null -> {
                        val rows = buildList {
                            add("Aspect Ratio" to aspects[aspect]); add("Playback Speed" to spd(speed))
                            if (jfMode) add("Quality" to qLabel)
                            add("Repeat Mode" to repeats[repeat]); add("Playback Info" to (if (showInfo) "On" else ""))
                        }
                        rows.forEachIndexed { i, (k, v) ->
                            item {
                                Box(if (i == 0) Modifier.focusRequester(first) else Modifier) {
                                    MenuRow(k, v) { when (k) {
                                        "Playback Info" -> { showInfo = !showInfo; settings.playerInfo = showInfo; onDone() }
                                        else -> sub = k
                                    } }
                                }
                            }
                        }
                    }
                    "Aspect Ratio" -> aspects.forEachIndexed { i, a -> item { Box(if (i == aspect) Modifier.focusRequester(first) else Modifier) {
                        TrackRow(a, i == aspect) { aspect = i; settings.playerAspect = i; onDone() } } } }
                    "Playback Speed" -> speeds.forEach { f -> item { Box(if (f == speed) Modifier.focusRequester(first) else Modifier) {
                        TrackRow(spd(f), f == speed) { onSpeed(f); onDone() } } } }
                    "Quality" -> qualities.forEach { (bps, label) -> item { Box(if (bps == quality) Modifier.focusRequester(first) else Modifier) {
                        TrackRow(label, bps == quality) { if (bps != quality) changeQuality(bps); onDone() } } } }
                    "Repeat Mode" -> repeats.forEachIndexed { i, r -> item { Box(if (i == repeat) Modifier.focusRequester(first) else Modifier) {
                        TrackRow(r, i == repeat) { repeat = i; settings.playerRepeat = i; player.repeatMode = if (i == 1) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF; onDone() } } } }
                }
            }
        }
    }

    @Composable
    private fun MenuRow(label: String, value: String, onClick: () -> Unit) {
        var focused by remember { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (focused) accent else Color.Transparent)
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = null, indication = null, onClick = onClick).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, style = osdText)
                if (value.isNotBlank()) Text(value, style = osdText.copy(fontSize = 20.sp, color = Color(0xB3FFFFFF)))
            }
            Icon(Icons.Rounded.ChevronRight, null, tint = Color.White, modifier = Modifier.size(30.dp))
        }
    }

    /** "Playback Info" overlay, the same groups the web player shows. */
    /** The info button's panel: what the title bar doesn't say. */
    @Composable
    private fun AboutPanel(item: Jellyfin.Item?, details: Jellyfin.Details?, leftMs: Long) {
        val more by produceState<Jellyfin.About?>(null, item?.id) {
            value = null
            value = item?.let { i -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { jf.about(i) }.getOrNull() } }
        }
        val scroll = rememberScrollState()
        val was = remember { intArrayOf(aboutScroll) }
        LaunchedEffect(aboutScroll) { val by = aboutScroll - was[0]; was[0] = aboutScroll; if (by != 0) scroll.animateScrollBy(by * 260f) }
        LaunchedEffect(item?.id) { scroll.scrollTo(0) }
        val body = osdText.copy(fontSize = 24.sp, lineHeight = 34.sp, color = Color(0xE6FFFFFF))
        val dimmed = body.copy(color = Color(0xA6FFFFFF))
        @Composable fun Part(label: String, text: String?) {
            if (text.isNullOrBlank()) return
            Column { Text(label, style = dimmed.copy(fontSize = 20.sp)); Text(text, style = body) }
        }
        Column(Modifier.fillMaxHeight().width(660.dp).padding(24.dp).clip(RoundedCornerShape(28.dp)).background(Color(0xF0121418))
            .verticalScroll(scroll).padding(36.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
            if (item != null) {
                Text(item.title, style = osdText.copy(fontSize = 36.sp, fontWeight = FontWeight.Medium))
                if (item.type == "Episode") Text(item.subtitle, style = body.copy(fontSize = 26.sp))
                more?.tagline?.let { Text(it, style = dimmed) }
                Text(item.overview?.ifBlank { null } ?: "No description for this one.", style = body)
                val scores = listOfNotNull((details?.community ?: item.rating)?.let { "★ %.1f / 10".format(it) },
                    (details?.critic ?: item.criticRating)?.let { "$it% critics" }, details?.official ?: item.officialRating)
                Part("Ratings", scores.joinToString("   ·   "))
                Part("Genres", (details?.genres?.ifEmpty { null } ?: item.genres).joinToString(", "))
                Part(if (item.type == "Episode") "First aired" else "Released", more?.aired ?: (details?.year ?: item.year)?.toString())
                if (leftMs > 0) Part("Ends at", SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(System.currentTimeMillis() + leftMs)))
                Part("Directed by", more?.directors?.joinToString(", "))
                Part("Cast", more?.cast?.joinToString("\n") { (n, r) -> if (r != null) "$n as $r" else n })
                Part("Studio", more?.studios?.joinToString(", "))
                Part("Picture", listOfNotNull(details?.video, details?.hdr).joinToString(", "))
                Part("Sound tracks", more?.audio?.joinToString("\n"))
                Part("Subtitles", more?.subtitles?.let { s -> if (s.size > 6) s.take(6).joinToString("\n") + "\nand ${s.size - 6} more" else s.joinToString("\n") })
                if (item.type == "Episode") Part("About the show", more?.showOverview)
            } else {
                Text(ytTitle.ifBlank { "Now playing" }, style = osdText.copy(fontSize = 34.sp, fontWeight = FontWeight.Medium))
                Part("Channel", ytAuthor)
                if (leftMs > 0) Part("Ends at", SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(System.currentTimeMillis() + leftMs)))
                Part("Chapters", ytChapters.joinToString("\n") { "${fmt(it.startMs)}  ${it.name}" })
            }
        }
    }

    @Composable
    private fun PlaybackInfo(item: Jellyfin.Item?, modifier: Modifier) {
        var tick by remember { mutableIntStateOf(0) }
        LaunchedEffect(Unit) { while (true) { delay(1000); tick++ } }
        val v = player.videoFormat; val a = player.audioFormat
        val dropped = remember(tick) { runCatching { player.videoDecoderCounters?.droppedBufferCount ?: 0 }.getOrDefault(0) }
        val rows = buildList {
            add("Player" to "ExoPlayer (${if (method == "DirectPlay") "Direct playing" else "Transcoding"})")
            add("Stream type" to (if (method == "DirectPlay") "Video (https)" else "HLS (https)"))
            add("Video size" to (v?.let { "${it.width}x${it.height}" } ?: "-"))
            add("Frames dropped" to "$dropped")
            add("Video codec" to (v?.let { listOfNotNull(it.sampleMimeType?.substringAfter('/')?.uppercase(), it.codecs).joinToString(" · ") } ?: "-"))
            add("Video attributes" to (v?.let { listOfNotNull(if (it.bitrate > 0) "%.1f Mbps".format(it.bitrate / 1e6) else null,
                if (it.frameRate > 0) "%.3f fps".format(it.frameRate) else null).joinToString(", ") } ?: "-"))
            add("Audio codec" to (a?.let { it.sampleMimeType?.substringAfter('/')?.uppercase() ?: "-" } ?: "-"))
            add("Audio attributes" to (a?.let { "${it.channelCount} Ch, ${it.sampleRate} Hz" + if (it.bitrate > 0) ", ${it.bitrate / 1000} kbps" else "" } ?: "-"))
            if (speedNow() != 1f) add("Speed" to "${speedNow()}x")
        }
        Column(modifier.clip(RoundedCornerShape(12.dp)).background(Color(0xCC000000)).padding(22.dp).width(560.dp)) {
            Text("Playback Info", style = osdText.copy(fontSize = 26.sp, fontWeight = FontWeight.Medium))
            Spacer(Modifier.height(10.dp))
            rows.forEach { (k, value) ->
                Row { Text(k, style = osdText.copy(fontSize = 18.sp, color = Color(0xB3FFFFFF)), modifier = Modifier.width(220.dp)); Text(value, style = osdText.copy(fontSize = 18.sp)) }
            }
        }
    }

    private fun speedNow() = player.playbackParameters.speed

    @Composable
    private fun TrackPicker(type: Int, onDone: () -> Unit) {
        val groups = player.currentTracks.groups.filter { it.type == type }
        val first = remember { FocusRequester() }
        LaunchedEffect(Unit) { delay(50); runCatching { first.requestFocus() } }
        Box(Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.CenterEnd) {
            LazyColumn(Modifier.width(520.dp).fillMaxHeight().background(Color(0xF0101010)).padding(28.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Text(if (type == C.TRACK_TYPE_AUDIO) "Audio" else "Subtitles", style = osdText.copy(fontSize = 24.sp)) }
                if (type == C.TRACK_TYPE_TEXT) item {
                    Box(Modifier.focusRequester(first)) {
                        TrackRow("Off", player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)) {
                            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build(); onDone()
                        }
                    }
                }
                if (type == C.TRACK_TYPE_AUDIO) {
                    // One row per language. YouTube returns the same language twice (MP4 and WEBM)
                    // and several bitrates per group; show it once and let ExoPlayer pick the bitrate.
                    val seen = HashSet<String>()
                    var firstRow = true
                    groups.forEach { g ->
                        val f = g.getTrackFormat(0)
                        val name = (f.label?.takeIf { it.isNotBlank() } ?: prettyLang(f.language)) ?: "Audio"
                        if (!seen.add(name)) return@forEach
                        val focusThis = firstRow; firstRow = false
                        item {
                            Box(if (focusThis) Modifier.focusRequester(first) else Modifier) {
                                TrackRow(name, g.isSelected) {
                                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                        .setTrackTypeDisabled(type, false)
                                        .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, (0 until g.length).toList())).build()
                                    onDone()
                                }
                            }
                        }
                    }
                } else groups.forEachIndexed { gi, g ->
                    for (t in 0 until g.length) {
                        val f = g.getTrackFormat(t)
                        val name = (f.label?.takeIf { it.isNotBlank() } ?: prettyLang(f.language)) ?: "Track ${gi + 1}"
                        item {
                            Box {
                                TrackRow(name, g.isTrackSelected(t)) {
                                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                        .setTrackTypeDisabled(type, false)
                                        .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, t)).build()
                                    onDone()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun TrackRow(label: String, selected: Boolean, onClick: () -> Unit) {
        var focused by remember { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (focused) accent else Color.Transparent)
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = null, indication = null, onClick = onClick).padding(14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(if (selected) Icons.Rounded.Check else Icons.Rounded.Remove, null, tint = if (selected) Color.White else Color.Transparent, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Text(label, style = osdText)
        }
    }
}
