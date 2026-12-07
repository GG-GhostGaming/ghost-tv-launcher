package online.ghostnode.tvlauncher

import android.util.Log
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.delay
import online.ghostnode.tvlauncher.ui.*
import java.util.UUID
import kotlin.concurrent.thread

/**
 * Play requests from inside a Multiview pane. While a Home pane is the one you're in,
 * [handler] is set and [PlayerActivity.start] hands the item to it instead of opening the
 * full-screen player.
 */
object PanePlay {
    /** One thing to play: a Jellyfin item, or ([testUrl]) a local test clip nothing is reported for. */
    data class Req(val id: String, val startTicks: Long, val testUrl: String? = null)
    /** Returns true if a pane took it. */
    @Volatile var handler: ((Req) -> Boolean)? = null
}

/**
 * Ghost TV's player inside a pane: decoded to a TextureView (drawn by the GPU like any
 * other UI), because the TV's one hardware video plane belongs to the HDMI pane. Watch
 * progress is reported to Jellyfin like the full player does.
 * Keys while you're in the pane: OK play / pause, Left / Right 10 s back / forward.
 * [focus]: take the keys (you're in this pane).
 */
@Composable
fun PanePlayer(req: PanePlay.Req, focus: Boolean, onEnded: () -> Unit) {
    val ctx = LocalContext.current
    val jf = remember { Jellyfin(Prefs(ctx)) }
    val session = remember(req) { UUID.randomUUID().toString().replace("-", "") }
    var title by remember(req) { mutableStateOf("") }
    var osdUntil by remember(req) { mutableLongStateOf(android.os.SystemClock.uptimeMillis() + 4000) }
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(true) }
    var loading by remember { mutableStateOf(true) }
    val player = remember(req) {
        ExoPlayer.Builder(ctx)
            .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
                androidx.media3.datasource.DefaultDataSource.Factory(ctx, androidx.media3.datasource.DefaultHttpDataSource.Factory()
                    .setDefaultRequestProperties(mapOf("Authorization" to jf.authHeader())))))
            .build()
    }
    val method = remember(req) { arrayOf("DirectPlay") }
    // Multiview behind an app (opened from Home in a pane): no sound or picture meanwhile.
    val lifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, player) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) { player.playWhenReady = false; playing = false }
        }
        lifecycle.addObserver(obs); onDispose { lifecycle.removeObserver(obs) }
    }
    DisposableEffect(req) {
        val startMs = req.startTicks / 10_000
        val url = req.testUrl ?: jf.directStreamUrl(req.id)
        Log.i("GhostPane", "play ${req.id} at ${startMs}ms")
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                Log.w("GhostPane", "error ${error.errorCodeName}", error)
                // Direct play didn't work on this TV: the server's HLS, from where it got to.
                if (req.testUrl == null && method[0] == "DirectPlay") {
                    method[0] = "Transcode"
                    player.setMediaItem(MediaItem.fromUri(jf.hlsUrl(req.id, session)), player.currentPosition); player.prepare()
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                loading = state == Player.STATE_BUFFERING
                if (state == Player.STATE_ENDED) onEnded()
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying || player.playWhenReady }
        })
        player.setMediaItem(MediaItem.fromUri(url), startMs)
        player.playWhenReady = true
        player.prepare()
        if (req.testUrl == null) {
            thread { jf.reportStart(req.id, startMs * 10_000, method[0], session) }
            thread { runCatching { jf.item(req.id) }.getOrNull()?.let { title = it.name } }
        } else title = "Test clip"
        onDispose {
            val p = player.currentPosition * 10_000
            if (req.testUrl == null) thread { jf.reportStopped(req.id, p, session) }
            Log.i("GhostPane", "stop ${req.id} at ${player.currentPosition}ms")
            player.release()
        }
    }
    // Progress: the bar, and Jellyfin every 10 s.
    LaunchedEffect(req) {
        var n = 0
        while (true) {
            pos = player.currentPosition; dur = player.duration.coerceAtLeast(0)
            if (++n % 20 == 0 && req.testUrl == null) {
                val p = pos * 10_000; val paused = !player.isPlaying
                thread { jf.reportProgress(req.id, p, paused, session) }
            }
            delay(500)
        }
    }
    val fr = remember { FocusRequester() }
    var has by remember { mutableStateOf(false) }
    // Keep asking until it has the keys (Home under it lets go a moment later).
    LaunchedEffect(focus) { if (focus) repeat(20) { delay(100); if (has) return@LaunchedEffect; runCatching { fr.requestFocus() } } }
    val now by produceState(android.os.SystemClock.uptimeMillis(), osdUntil) { while (true) { value = android.os.SystemClock.uptimeMillis(); delay(250) } }
    Box(Modifier.fillMaxSize().background(Color.Black)
        .onFocusChanged { has = it.isFocused }
        .focusRequester(fr).focusable()
        .onKeyEvent { e ->
            val k = e.nativeKeyEvent
            if (k.action != android.view.KeyEvent.ACTION_DOWN) return@onKeyEvent when (k.keyCode) {
                android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER,
                android.view.KeyEvent.KEYCODE_DPAD_LEFT, android.view.KeyEvent.KEYCODE_DPAD_RIGHT,
                android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> true
                else -> false
            }
            osdUntil = android.os.SystemClock.uptimeMillis() + 3500
            when (k.keyCode) {
                android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER, android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (k.repeatCount == 0) { player.playWhenReady = !player.playWhenReady; playing = player.playWhenReady }
                    true
                }
                android.view.KeyEvent.KEYCODE_DPAD_LEFT -> { player.seekTo((player.currentPosition - 10_000).coerceAtLeast(0)); true }
                android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> { player.seekTo(player.currentPosition + 10_000); true }
                // Up / Down: show where you are, and stay in the pane.
                android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN -> true
                else -> false
            }
        }) {
        AndroidView(factory = { c -> TextureView(c).also { player.setVideoTextureView(it) } },
            onRelease = { player.clearVideoTextureView(it) }, modifier = Modifier.fillMaxSize())
        if (now < osdUntil || !playing || loading) Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 18.dp, vertical = 12.dp)) {
            Text(listOfNotNull(title.ifBlank { null }, if (loading) "Loading…" else if (!playing) "Paused" else null).joinToString(" · "),
                style = Type.label, maxLines = 1)
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x33FFFFFF))) {
                if (dur > 0) Box(Modifier.fillMaxWidth((pos.toFloat() / dur).coerceIn(0f, 1f)).fillMaxHeight().background(LocalAccent.current))
            }
            Spacer(Modifier.height(6.dp))
            Text("${fmt(pos)} / ${fmt(dur)}   ·   OK pause  ·  ◀ ▶ 10 s  ·  Back stop", style = Type.small)
        }
    }
}

private fun fmt(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
