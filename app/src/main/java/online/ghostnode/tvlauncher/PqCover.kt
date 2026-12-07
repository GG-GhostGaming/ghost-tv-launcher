package online.ghostnode.tvlauncher

import android.content.Context
import android.content.Intent
import android.media.tv.TvContract
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager
import android.media.tv.TvView
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import online.ghostnode.tvlauncher.ui.*

/** HDMI inputs with a device that's on (TvInputManager state 0). */
internal fun connectedHdmi(ctx: Context): List<String> = try {
    val tim = ctx.getSystemService(TvInputManager::class.java)
    tim.tvInputList.filter { it.type == TvInputInfo.TYPE_HDMI }.map { it.id }
        .filter { runCatching { tim.getInputState(it) }.getOrDefault(2) == 0 }.sorted()
} catch (t: Throwable) { emptyList() }

/**
 * A full screen cover over the whole TV while [PqWorker] gets the inputs ready behind it.
 * Opaque: the hardware video plane under it never shows.
 */
@Composable
fun PqCover(restore: Boolean, inputs: List<String>, text: String, onDone: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Bg), contentAlignment = Alignment.Center) {
        PqWorker(restore, inputs, onDone)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text, style = Type.heroSub)
            Spacer(Modifier.height(10.dp))
            Text("Getting the picture ready", style = Type.body)
        }
    }
}

/**
 * Opens each of [inputs] in turn in a hidden 2 dp player (sound off) so it becomes the TV's
 * current input, and prepares its picture profile for Multiview or gives it back its own
 * values ([restore]). Draws nothing: put it under something opaque (Home, [PqCover]).
 * [onDone] once all are done and the backlight settled.
 */
@Composable
fun PqWorker(restore: Boolean, inputs: List<String>, onDone: () -> Unit) {
    val ctx = LocalContext.current.applicationContext
    var current by remember { mutableStateOf<String?>(null) }
    val available = remember { Channel<String>(Channel.UNLIMITED) }
    current?.let { id ->
        key(id) {
            AndroidView(factory = { c ->
                TvView(c).apply {
                    setZOrderOnTop(true)   // never given a picture: no black backdrop layer
                    isFocusable = false; descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    setStreamVolume(0f)
                    setCallback(object : TvView.TvInputCallback() {
                        override fun onVideoAvailable(inputId: String) { available.trySend(inputId) }
                    })
                    tune(id, TvContract.buildChannelUriForPassthroughInput(id))
                    setStreamVolume(0f)
                }
            }, onRelease = { runCatching { it.reset() } }, modifier = Modifier.size(2.dp))
        }
    }
    LaunchedEffect(Unit) {
        val t0 = SystemClock.elapsedRealtime()
        for (id in inputs) {
            current = id
            // The TV loads the input's picture profile around the time its picture arrives.
            withTimeoutOrNull(6000) { while (available.receive() != id) Unit }
            delay(900)
            val ok = withContext(Dispatchers.IO) {
                runCatching { if (restore) PqProfile.restoreCurrent(ctx, id) else PqProfile.prepareCurrent(ctx, id) }
                    .onFailure { Log.w("GhostPq", "profile $id", it) }.getOrDefault(false)
            }
            Log.i("GhostPq", "${if (restore) "restore" else "prepare"} $id -> $ok")
        }
        // Leave the last input open while the backlight settles (TCL ramps it over ~2 s).
        delay(if (restore) 400 else 2200)
        current = null
        Log.i("GhostPq", "${if (restore) "restore" else "prepare"} done in ${SystemClock.elapsedRealtime() - t0} ms")
        onDone()
    }
}

/**
 * Puts the user's own picture settings back after Multiview, on Home and in the background:
 * Home is this app, so it opens the inputs in a hidden player under its own screen. Also
 * catches whatever an earlier Multiview left behind (crash, force-stop, the TV turned off).
 * A restore cut short (an app opened from Home) keeps its records and runs next time.
 */
object PqRestore {
    /** Inputs to restore now; Home shows a [PqWorker] for them while set. */
    var todo by mutableStateOf<List<String>?>(null)
    private var lastTry = 0L

    /** Home resumed: restore anything left over (not more than once a minute on failure). */
    fun check(ctx: Context) {
        if (MultiViewActivity.running || todo != null) return
        if (lastTry != 0L && SystemClock.elapsedRealtime() - lastTry < 60_000L) return
        Thread {
            val list = PqProfile.pending(ctx).intersect(connectedHdmi(ctx).toSet()).toList()
            if (list.isEmpty() || !ShizukuShell.hasPermission()) return@Thread
            lastTry = SystemClock.elapsedRealtime()
            Log.i("GhostPq", "restoring picture settings in the background for $list")
            android.os.Handler(android.os.Looper.getMainLooper()).post { if (!MultiViewActivity.running) todo = list }
        }.start()
    }
}
