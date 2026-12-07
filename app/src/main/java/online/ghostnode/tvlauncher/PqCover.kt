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
 * A full screen cover over the whole TV while, behind it, each of [inputs] is opened in
 * turn (sound off) so it becomes the TV's current input, and its picture profile is
 * prepared for Multiview or given back its own values ([restore]). Opaque: the hardware
 * video plane under it never shows. [onDone] once all are done and the backlight settled.
 */
@Composable
fun PqCover(restore: Boolean, inputs: List<String>, text: String, onDone: () -> Unit) {
    val ctx = LocalContext.current.applicationContext
    var current by remember { mutableStateOf<String?>(null) }
    val available = remember { Channel<String>(Channel.UNLIMITED) }
    Box(Modifier.fillMaxSize().background(Bg), contentAlignment = Alignment.Center) {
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
                }, onRelease = { runCatching { it.reset() } }, modifier = Modifier.align(Alignment.TopStart).size(2.dp))
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text, style = Type.heroSub)
            Spacer(Modifier.height(10.dp))
            Text("Getting the picture ready", style = Type.body)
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
        Log.i("GhostPq", "cover done in ${SystemClock.elapsedRealtime() - t0} ms")
        onDone()
    }
}

/**
 * Puts the user's own picture settings back after Multiview couldn't (crash, Home, the
 * TV turned off): started from Home when [PqProfile.pending] inputs are connected.
 */
class RestorePqActivity : ComponentActivity() {
    companion object {
        private var lastTry = 0L
        /** Called from Home: restores if anything is left over and it's worth a try. */
        fun maybeStart(ctx: Context) {
            if (MultiViewActivity.running) return
            if (SystemClock.elapsedRealtime() - lastTry < 10 * 60_000L && lastTry != 0L) return
            Thread {
                val todo = PqProfile.pending(ctx).intersect(connectedHdmi(ctx).toSet())
                if (todo.isEmpty() || !ShizukuShell.hasPermission()) return@Thread
                lastTry = SystemClock.elapsedRealtime()
                Log.i("GhostPq", "restoring left-over picture settings for $todo")
                ctx.startActivity(Intent(ctx, RestorePqActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.start()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this)
        val todo = PqProfile.pending(this).intersect(connectedHdmi(this).toSet()).toList()
        if (todo.isEmpty()) { finish(); return }
        setContent {
            GhostTheme(Color(prefs.accent), prefs.uiScale / 100f) {
                BackHandler { }   // a few seconds: let it finish
                PqCover(restore = true, inputs = todo, text = "Restoring picture settings") { finish() }
            }
        }
    }

    override fun onStop() { super.onStop(); if (!isFinishing) finish() }
}
