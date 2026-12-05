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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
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
        val JF_BLUE = Color(0xFF00A4DC) // Jellyfin web accent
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

    // OSD state shared with key handling
    private var osd by mutableStateOf(true)
    private var lastInput by mutableLongStateOf(System.currentTimeMillis())
    private var seekFlash by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val prefs = Prefs(this)
        jf = Jellyfin(prefs)
        itemId = intent.getStringExtra("id") ?: return finish()
        val startMs = intent.getLongExtra("start", 0) / 10_000

        player = ExoPlayer.Builder(this, DefaultRenderersFactory(this)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
            .setEnableDecoderFallback(true)).build()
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
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) finish() }
        })
        player.setMediaItem(MediaItem.fromUri(Uri.parse(jf.directStreamUrl(itemId))), startMs)
        player.prepare()
        player.playWhenReady = true
        thread { jf.reportStart(itemId, startMs * 10_000, method, session) }

        setContent { GhostTheme(JF_BLUE) { PlayerScreen() } }
    }

    // ---- Remote keys while the OSD is hidden (Jellyfin web behaviour) ----------
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        lastInput = System.currentTimeMillis()
        if (event.action == KeyEvent.ACTION_DOWN) when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { togglePlay(); osd = true; return true }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { player.play(); return true }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { player.pause(); osd = true; return true }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seekBy(30_000); return true }
            KeyEvent.KEYCODE_MEDIA_REWIND -> { seekBy(-10_000); return true }
        }
        if (!osd && event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { seekBy(-10_000); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { seekBy(30_000); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { togglePlay(); osd = true; return true }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> { osd = true; return true }
            }
        }
        if (!osd && event.action == KeyEvent.ACTION_UP && event.keyCode in setOf(
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN)) return true
        return super.dispatchKeyEvent(event)
    }

    private fun togglePlay() { if (player.isPlaying) player.pause() else player.play() }

    private fun seekBy(ms: Long) {
        val to = (player.currentPosition + ms).coerceIn(0, player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE)
        player.seekTo(to)
        seekFlash = (if (ms > 0) "+" else "−") + "${kotlin.math.abs(ms) / 1000}s"
    }

    override fun onPause() { super.onPause(); player.pause() }

    override fun onDestroy() {
        val pos = player.currentPosition * 10_000
        thread { jf.reportStopped(itemId, pos, session) }
        player.release()
        super.onDestroy()
    }

    // ---- UI ----------------------------------------------------------------------

    @Composable
    private fun PlayerScreen() {
        var item by remember { mutableStateOf<Jellyfin.Item?>(null) }
        var pos by remember { mutableLongStateOf(0L) }
        var dur by remember { mutableLongStateOf(0L) }
        var buf by remember { mutableLongStateOf(0L) }
        var playing by remember { mutableStateOf(true) }
        var trackDialog by remember { mutableStateOf<Int?>(null) } // C.TRACK_TYPE_AUDIO / TEXT
        val playFocus = remember { FocusRequester() }

        LaunchedEffect(Unit) { item = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { jf.item(itemId) } }
        // Progress ticker + report to Jellyfin every 10 s
        LaunchedEffect(Unit) {
            var n = 0
            while (true) {
                pos = player.currentPosition; dur = player.duration.coerceAtLeast(0); buf = player.bufferedPosition
                playing = player.isPlaying
                if (++n % 20 == 0) { val p = pos * 10_000; val paused = !playing; thread { jf.reportProgress(itemId, p, paused, session) } }
                delay(500)
            }
        }
        // Auto-hide the OSD after 4 s without input while playing
        LaunchedEffect(osd, lastInput, playing) {
            if (osd && playing && trackDialog == null) { delay(4000); if (System.currentTimeMillis() - lastInput >= 3900) osd = false }
        }
        LaunchedEffect(seekFlash) { if (seekFlash != null) { delay(900); seekFlash = null } }
        LaunchedEffect(osd) { if (osd) { delay(50); runCatching { playFocus.requestFocus() } } }

        BackHandler {
            when {
                trackDialog != null -> trackDialog = null
                osd -> osd = false
                else -> finish()
            }
        }

        Box(Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(factory = { c -> PlayerView(c).apply {
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                player = this@PlayerActivity.player
            } }, modifier = Modifier.fillMaxSize())

            seekFlash?.let { s ->
                Text(s, style = TextStyle(color = Color.White, fontSize = 40.sp, fontWeight = FontWeight.Medium),
                    modifier = Modifier.align(Alignment.Center).clip(RoundedCornerShape(12.dp)).background(Color(0x99000000)).padding(horizontal = 28.dp, vertical = 14.dp))
            }

            AnimatedVisibility(osd, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize()) {
                    // Top bar: back + title (Jellyfin web .videoOsdHeader)
                    Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent)))
                        .padding(horizontal = 48.dp, vertical = 28.dp), verticalAlignment = Alignment.CenterVertically) {
                        OsdButton(Icons.Rounded.ArrowBack, "Back") { finish() }
                        Spacer(Modifier.width(16.dp))
                        Column {
                            Text(item?.title ?: "", style = TextStyle(color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Medium))
                            if (item?.type == "Episode") Text(item!!.subtitle, style = TextStyle(color = Color(0xCCFFFFFF), fontSize = 18.sp))
                        }
                    }
                    // Bottom: slider + controls (Jellyfin web .videoOsdBottom)
                    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000))))
                        .padding(start = 48.dp, end = 48.dp, top = 60.dp, bottom = 36.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(fmt(pos), style = osdText)
                            Spacer(Modifier.width(16.dp))
                            SeekBar(pos, buf, dur, Modifier.weight(1f)) { ms -> player.seekTo(ms) }
                            Spacer(Modifier.width(16.dp))
                            Text(fmt(dur), style = osdText)
                        }
                        Spacer(Modifier.height(18.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OsdButton(Icons.Rounded.Replay10, "Rewind") { seekBy(-10_000) }
                            Box(Modifier.focusRequester(playFocus)) {
                                OsdButton(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play/pause", big = true) { togglePlay() }
                            }
                            OsdButton(Icons.Rounded.Forward30, "Fast forward") { seekBy(30_000) }
                            Spacer(Modifier.weight(1f))
                            val ends = if (dur > 0) SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(System.currentTimeMillis() + (dur - pos))) else ""
                            if (ends.isNotBlank()) Text("Ends at $ends", style = osdText.copy(color = Color(0xB3FFFFFF)))
                            Spacer(Modifier.width(20.dp))
                            OsdButton(Icons.Rounded.Audiotrack, "Audio") { trackDialog = C.TRACK_TYPE_AUDIO }
                            OsdButton(Icons.Rounded.ClosedCaption, "Subtitles") { trackDialog = C.TRACK_TYPE_TEXT }
                        }
                    }
                }
            }

            trackDialog?.let { type -> TrackPicker(type) { trackDialog = null } }
        }
    }

    private val osdText = TextStyle(color = Color.White, fontSize = 18.sp)

    private fun fmt(ms: Long): String {
        val s = ms / 1000; val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }

    @Composable
    private fun OsdButton(icon: ImageVector, desc: String, big: Boolean = false, onClick: () -> Unit) {
        var focused by remember { mutableStateOf(false) }
        val size = if (big) 72.dp else 56.dp
        Box(Modifier.padding(horizontal = 6.dp).size(size).clip(CircleShape)
            .background(if (focused) JF_BLUE else Color.Transparent)
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = null, indication = null) { lastInput = System.currentTimeMillis(); onClick() },
            contentAlignment = Alignment.Center) {
            Icon(icon, desc, tint = Color.White, modifier = Modifier.size(if (big) 46.dp else 32.dp))
        }
    }

    @Composable
    private fun SeekBar(pos: Long, buf: Long, dur: Long, modifier: Modifier, onSeek: (Long) -> Unit) {
        var focused by remember { mutableStateOf(false) }
        val frac = if (dur > 0) pos.toFloat() / dur else 0f
        val bfrac = if (dur > 0) buf.toFloat() / dur else 0f
        Box(modifier.height(28.dp).onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                lastInput = System.currentTimeMillis()
                when (e.key) {
                    Key.DirectionLeft -> { onSeek((pos - 10_000).coerceAtLeast(0)); true }
                    Key.DirectionRight -> { onSeek((pos + 30_000).coerceAtMost(dur)); true }
                    else -> false
                }
            }.focusable(), contentAlignment = Alignment.CenterStart) {
            val h = if (focused) 8.dp else 5.dp
            Box(Modifier.fillMaxWidth().height(h).clip(RoundedCornerShape(4.dp)).background(Color(0x40FFFFFF)))
            Box(Modifier.fillMaxWidth(bfrac.coerceIn(0f, 1f)).height(h).clip(RoundedCornerShape(4.dp)).background(Color(0x66FFFFFF)))
            Box(Modifier.fillMaxWidth(frac.coerceIn(0f, 1f)).height(h).clip(RoundedCornerShape(4.dp)).background(JF_BLUE))
            if (focused) Box(Modifier.fillMaxWidth(frac.coerceIn(0f, 1f)).wrapContentWidth(Alignment.End)) {
                Box(Modifier.size(20.dp).clip(CircleShape).background(Color.White))
            }
        }
    }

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
                groups.forEachIndexed { gi, g ->
                    for (t in 0 until g.length) {
                        val f = g.getTrackFormat(t)
                        val name = listOfNotNull(f.label, f.language?.let { Locale(it).displayLanguage }, f.codecs, f.channelCount.takeIf { it > 0 }?.let { "${it}ch" })
                            .distinct().joinToString(" · ").ifBlank { "Track ${gi + 1}" }
                        item {
                            val mod = if (type == C.TRACK_TYPE_AUDIO && gi == 0 && t == 0) Modifier.focusRequester(first) else Modifier
                            Box(mod) {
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
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (focused) JF_BLUE else Color.Transparent)
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = null, indication = null, onClick = onClick).padding(14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(if (selected) Icons.Rounded.Check else Icons.Rounded.Remove, null, tint = if (selected) Color.White else Color.Transparent, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Text(label, style = osdText)
        }
    }
}
