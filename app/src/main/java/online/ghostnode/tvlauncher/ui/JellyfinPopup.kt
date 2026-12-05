package online.ghostnode.tvlauncher.ui

import android.annotation.SuppressLint
import android.util.Log
import android.view.KeyEvent
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import online.ghostnode.tvlauncher.PlayerActivity
import online.ghostnode.tvlauncher.Prefs
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Your Jellyfin server's own page for an item (series, season, movie, collection) or a
 * library, in a pop-up over Home: a closer look with everything the server knows, without
 * leaving the Home screen. Back closes it (or steps back inside it first).
 *
 * Android's built-in WebView, signed in with Ghost TV's Jellyfin login, in Jellyfin's TV
 * layout. The WebView is destroyed when the pop-up closes, so nothing stays in memory.
 * Play on the page hands the video to Ghost TV's own player.
 */
object JellyfinPopup {
    var route by mutableStateOf<String?>(null)

    fun details(id: String) { route = "#/details?id=$id" }

    fun library(id: String, collectionType: String) { route = when (collectionType) {
        "tvshows" -> "#/tv?topParentId=$id&collectionType=tvshows"
        "movies" -> "#/movies?topParentId=$id&collectionType=movies"
        "music" -> "#/music?topParentId=$id&collectionType=music"
        else -> "#/list?parentId=$id"
    } }

    /** Types the player can't play directly: these open the pop-up instead. */
    val BROWSE_TYPES = setOf("Series", "Season", "BoxSet", "Folder", "CollectionFolder", "Playlist", "MusicAlbum", "MusicArtist", "Person", "Studio", "Genre")
}

/** Put once in the Home UI. */
@Composable
fun JellyfinPopupHost() {
    val r = JellyfinPopup.route ?: return
    key(r) { PopupDialog(r) { JellyfinPopup.route = null } }
}

private const val POPUP_W = 1520f

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun PopupDialog(route: String, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    val server = remember { prefs.jfServer.trimEnd('/') }
    var web by remember { mutableStateOf<WebView?>(null) }
    var loaded by remember { mutableStateOf(false) }
    val grid = androidx.compose.ui.platform.LocalDensity.current

    // The server's id goes into the page's stored login.
    var serverId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        serverId = withContext(Dispatchers.IO) { runCatching {
            val c = URL("$server/System/Info/Public").openConnection() as HttpURLConnection
            c.connectTimeout = 5000; c.readTimeout = 8000
            try { JSONObject(c.inputStream.bufferedReader().readText()).optString("Id") } finally { c.disconnect() }
        }.getOrNull().orEmpty() }
    }
    var booted by remember { mutableStateOf(false) }
    LaunchedEffect(web, serverId) {
        val w = web ?: return@LaunchedEffect; val sid = serverId ?: return@LaunchedEffect
        if (booted) return@LaunchedEffect
        booted = true
        // Load only once the pop-up has its final size: a page started in a not-yet-sized
        // window places focus for that tiny window and stays scrolled.
        repeat(60) { if (w.width >= 1000 && w.height >= 500 && w.isAttachedToWindow) return@repeat; kotlinx.coroutines.delay(50) }
        Log.i("GhostWeb", "pop-up web view ${w.width}x${w.height}")
        val creds = JSONObject().put("Servers", JSONArray().put(JSONObject()
            .put("Id", sid).put("ManualAddress", server).put("LastConnectionMode", 2)
            .put("AccessToken", prefs.jfToken).put("UserId", prefs.jfUserId)
            .put("DateLastAccessed", System.currentTimeMillis()))).toString()
        val target = "$server/web/index.html$route" + (if (sid.isNotBlank()) "&serverId=$sid" else "")
        // A tiny page on the server's origin stores the login and TV layout, then replaces
        // itself with the real page (so Back never lands on it).
        val boot = "<html><body style='background:#101114'><script>" +
            "localStorage.setItem('jellyfin_credentials'," + JSONObject.quote(creds) + ");" +
            "localStorage.setItem('_deviceId2'," + JSONObject.quote(prefs.deviceId) + ");" +
            "localStorage.setItem('layout','tv');" +
            "location.replace(" + JSONObject.quote(target) + ");</script></body></html>"
        w.loadDataWithBaseURL("$server/web/ghost-boot", boot, "text/html", "utf-8", null)
    }
    DisposableEffect(Unit) { onDispose { web?.let { it.stopLoading(); it.destroy() }; web = null } }

    fun back() { val w = web; if (w != null && w.canGoBack()) w.goBack() else onDone() }

    androidx.compose.ui.window.Dialog(onDismissRequest = { back() },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
      CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides grid) {
        Box(Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.Center) {
            // Jellyfin's TV layout is made for a full screen: the page is laid out full screen
            // (and stays fully on screen as far as the WebView knows; a clipped WebView scrolls
            // focus into the uncovered part only) and is only drawn smaller, 79%, with rounded corners.
            val scale = POPUP_W / 1920f
            Box(Modifier.fillMaxSize()) {
                AndroidView(modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleX = scale; scaleY = scale; clip = true; shape = RoundedCornerShape((28 / scale).dp)
                }, factory = { c ->
                    WebView(c).apply {
                        setBackgroundColor(android.graphics.Color.parseColor("#101114"))
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        isFocusable = true; isFocusableInTouchMode = true
                        addJavascriptInterface(object {
                            @JavascriptInterface fun play(id: String, ticks: String) = post {
                                Log.i("GhostWeb", "page wants to play $id; handing to the player")
                                PlayerActivity.start(c, id, ticks.toLongOrNull() ?: 0L)
                                // Off the page's video screen, so the pop-up is back on the details.
                                postDelayed({ if (url?.contains("#/video") == true) goBack() }, 400)
                            }
                        }, "GhostTV")
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView, p: Int) { if (p >= 100 && view.url?.contains("ghost-boot") == false) loaded = true }
                        }
                        webViewClient = object : WebViewClient() {
                            // Only your server inside the pop-up.
                            override fun shouldOverrideUrlLoading(view: WebView, r: WebResourceRequest) = !r.url.toString().startsWith(server)
                            override fun onPageFinished(view: WebView, url: String?) {
                                view.evaluateJavascript(HANDOFF_JS, null)
                                // Opening, the page ends up scrolled to the focused Play button (header, poster
                                // and title out of view): back to the top once it has drawn.
                                if (url?.contains("ghost-boot") == false) listOf(600L, 1500L).forEach { d ->
                                    view.postDelayed({ view.evaluateJavascript(TO_TOP_JS, null) }, d)
                                }
                            }
                        }
                        // Back inside the page first; the pop-up closes once there's nowhere left to go.
                        setOnKeyListener { _, code, e ->
                            if (code == KeyEvent.KEYCODE_BACK) { if (e.action == KeyEvent.ACTION_UP) back(); true } else false
                        }
                        web = this
                        post { requestFocus() }
                    }
                })
                if (!loaded) Box(Modifier.align(Alignment.Center).size(POPUP_W.dp, (1080 * scale).dp).clip(RoundedCornerShape(28.dp))
                    .background(Color(0xFF101114)), contentAlignment = Alignment.Center) { Text("Loading from your server…", style = Type.body) }
            }
        }
      }
    }
}

/**
 * Play on the page → Ghost TV's player. Videos on the page stay muted and hidden; when the
 * page tells the server it started playing (POST /Sessions/Playing, with item and position),
 * that goes to the native player and the page's video is stopped.
 */
private const val TO_TOP_JS = """
(function(){
  window.scrollTo(0, 0);
  document.querySelectorAll('*').forEach(function(e){ if (e.scrollTop > 0) e.scrollTop = 0; });
})();
"""

private const val HANDOFF_JS = """
(function(){
  if (window.__ghostHandoff) return; window.__ghostHandoff = 1;
  setInterval(function(){
    document.querySelectorAll('video').forEach(function(v){ v.muted = true; v.style.visibility = 'hidden'; });
  }, 100);
  function seen(url, body){
    try {
      if (!/\/Sessions\/Playing(\?|$)/i.test(url)) return;
      var b = typeof body === 'string' ? JSON.parse(body) : null;
      if (!b || !b.ItemId) return;
      document.querySelectorAll('video').forEach(function(v){ try { v.pause(); } catch(e){} });
      GhostTV.play(String(b.ItemId), String(b.PositionTicks || 0));
    } catch(e) {}
  }
  var f = window.fetch;
  window.fetch = function(input, init){
    try { seen(typeof input === 'string' ? input : input.url, init && init.body); } catch(e) {}
    return f.apply(this, arguments);
  };
  var o = XMLHttpRequest.prototype.open, s = XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.open = function(m, u){ this.__u = u; return o.apply(this, arguments); };
  XMLHttpRequest.prototype.send = function(body){ try { seen(this.__u, body); } catch(e) {} return s.apply(this, arguments); };
})();
"""
