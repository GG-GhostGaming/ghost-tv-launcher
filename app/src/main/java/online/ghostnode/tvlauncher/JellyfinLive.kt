package online.ghostnode.tvlauncher

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Live updates from your Jellyfin server: one WebSocket (the same one Jellyfin's own apps keep
 * open) while Ghost TV's Home is on screen. When the server says libraries or items changed
 * (new library, new episode, metadata edits) or your watch progress changed on another
 * device, Home reloads its rows: [version] goes up. Changes are batched (a library scan
 * sends many), and nothing runs while Home isn't showing.
 */
object JellyfinLive {
    private const val TAG = "GhostLive"
    /** Goes up when Home should reload from the server. */
    var version by mutableIntStateOf(0)
        private set

    private val main = Handler(Looper.getMainLooper())
    private val client by lazy { OkHttpClient.Builder().pingInterval(30, TimeUnit.SECONDS).build() }
    private var socket: WebSocket? = null
    private var wanted = false
    private var prefs: Prefs? = null
    private var retryMs = 2000L
    private val bump = Runnable { version++; Log.i(TAG, "server changed: reloading Home") }
    private val reconnect = Runnable { connect() }

    /** Reload Home now (e.g. the Jellyfin pop-up closed: you may have changed things in it). */
    fun refresh(why: String) { main.removeCallbacks(bump); version++; Log.i(TAG, "$why: reloading Home") }
    private val keepAlive = object : Runnable {
        override fun run() { socket?.send("""{"MessageType":"KeepAlive"}"""); main.postDelayed(this, 30_000) }
    }

    /** Home is showing: stay connected. */
    fun start(p: Prefs) { prefs = p; if (wanted) return; wanted = true; connect() }

    /** Home is hidden: let go of the connection. */
    fun stop() {
        wanted = false
        main.removeCallbacks(reconnect); main.removeCallbacks(keepAlive)
        socket?.close(1000, null); socket = null
    }

    private fun connect() {
        val p = prefs ?: return
        if (!wanted || socket != null) return
        val jf = Jellyfin(p)
        if (!jf.signedIn) return
        val url = p.jfServer.trimEnd('/').replaceFirst(Regex("^http"), "ws") + "/socket?deviceId=${p.deviceId}"
        val req = Request.Builder().url(url).header("Authorization", jf.authHeader()).build()
        socket = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, r: Response) {
                Log.i(TAG, "connected"); retryMs = 2000
                main.post { main.removeCallbacks(keepAlive); main.postDelayed(keepAlive, 30_000) }
            }
            override fun onMessage(ws: WebSocket, text: String) {
                val type = runCatching { JSONObject(text).optString("MessageType") }.getOrNull() ?: return
                when (type) {
                    // Items/libraries added, changed or removed; watch progress from another device;
                    // your account changed (e.g. given access to a new library).
                    "LibraryChanged", "UserDataChanged", "UserUpdated" -> changed(type)
                    "ForceKeepAlive" -> ws.send("""{"MessageType":"KeepAlive"}""")
                }
            }
            override fun onClosed(ws: WebSocket, code: Int, reason: String) { dropped(ws, "closed $code") }
            override fun onFailure(ws: WebSocket, t: Throwable, r: Response?) { dropped(ws, "failed ${r?.code ?: ""} ${t.message}") }
        })
    }

    private fun changed(type: String) { main.post {
        Log.i(TAG, type)
        // A scan or a few quick edits come as a burst: reload once it settles.
        main.removeCallbacks(bump); main.postDelayed(bump, if (type == "UserDataChanged") 700 else 3000)
    } }

    private fun dropped(ws: WebSocket, why: String) { main.post {
        if (socket !== ws) return@post
        socket = null; main.removeCallbacks(keepAlive)
        Log.w(TAG, "connection $why")
        if (wanted) { main.postDelayed(reconnect, retryMs); retryMs = (retryMs * 2).coerceAtMost(60_000) }
    } }
}
