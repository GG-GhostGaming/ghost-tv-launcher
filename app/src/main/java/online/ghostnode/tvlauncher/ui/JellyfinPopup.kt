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
import androidx.compose.ui.graphics.toArgb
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
    /** The page showing (with when it was asked for, so asking again for the same page reopens it). */
    var open by mutableStateOf<Pair<String, Long>?>(null)
    val isOpen get() = open != null
    /** Closing reloads Home: favorites, watched state or progress may have changed in the page. */
    fun close() { if (open != null) { open = null; online.ghostnode.tvlauncher.JellyfinLive.refresh("pop-up closed") } }
    private fun show(route: String) { open = route to System.nanoTime() }

    fun details(id: String) = show("#/details?id=$id")

    fun library(id: String, collectionType: String) = show(when (collectionType) {
        "tvshows" -> "#/tv?topParentId=$id&collectionType=tvshows"
        "movies" -> "#/movies?topParentId=$id&collectionType=movies"
        "music" -> "#/music?topParentId=$id&collectionType=music"
        else -> "#/list?parentId=$id"
    })

    /** Types the player can't play directly: these open the pop-up instead. */
    val BROWSE_TYPES = setOf("Series", "Season", "BoxSet", "Folder", "CollectionFolder", "Playlist", "MusicAlbum", "MusicArtist", "Person", "Studio", "Genre")
}

/** Put once in the Home UI. */
@Composable
fun JellyfinPopupHost() {
    val o = JellyfinPopup.open ?: return
    val ctx = LocalContext.current
    // A plain Android dialog window holding the WebView: the remote's keys go straight to the
    // page (Jellyfin does its own D-pad navigation), with nothing of Compose in between.
    DisposableEffect(o) {
        val d = JellyfinPopupWindow(ctx, o.first) { if (JellyfinPopup.open == o) JellyfinPopup.close() }
        d.show()
        onDispose { d.close() }
    }
}

/** Pop-up size on the 1920×1080 screen: the page is laid out full screen and drawn at 79%. */
private const val SCALE = 0.79f
/** Your Jellyfin web theme's accent (its lines and focus rings are pure red). */
private val FRAME_COLOR = android.graphics.Color.parseColor("#FF0000")
/** Frame line width, dp (3 px on this TV). */
private const val FRAME_W = 1.5f
private val DPAD_KEYS = setOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER)

@SuppressLint("SetJavaScriptEnabled")
private class JellyfinPopupWindow(ctx: android.content.Context, private val route: String, private val onClosed: () -> Unit) :
    android.app.Dialog(ctx, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen) {

    private val prefs = Prefs(ctx)
    private val server = prefs.jfServer.trimEnd('/')
    private var web: WebView? = null
    private var closed = false

    init {
        window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.6f)
            setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
            setWindowAnimations(android.R.style.Animation_Dialog)
        }
        setOnDismissListener { if (!closed) { closed = true; destroyWeb(); onClosed() } }
        buildViews(ctx)
    }

    private fun px(v: Float) = v * context.resources.displayMetrics.density

    private fun buildViews(ctx: android.content.Context) {
        val root = android.widget.FrameLayout(ctx)
        val dm = ctx.resources.displayMetrics
        val w = dm.widthPixels; val h = dm.heightPixels
        val pw = (w * SCALE).toInt(); val ph = (h * SCALE).toInt()
        val radius = px(16f)

        // Frame: one border in your Jellyfin web theme's accent (red, as on the page's own lines).
        val rim = android.view.View(ctx).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = radius + px(FRAME_W); setColor(android.graphics.Color.parseColor("#101114"))
                setStroke(px(FRAME_W).toInt(), FRAME_COLOR)
            }
        }
        root.addView(rim, android.widget.FrameLayout.LayoutParams(pw + px(2 * FRAME_W).toInt(), ph + px(2 * FRAME_W).toInt(), android.view.Gravity.CENTER))

        val loading = android.widget.TextView(ctx).apply {
            text = "Loading from your server…"; setTextColor(android.graphics.Color.argb(0xB3, 0xFF, 0xFF, 0xFF)); textSize = 16f
        }
        root.addView(loading, android.widget.FrameLayout.LayoutParams(-2, -2, android.view.Gravity.CENTER))

        // The page: laid out full screen (Jellyfin's TV layout is made for that; the WebView
        // also sees itself fully on screen) and only drawn smaller, with rounded corners.
        val v = WebView(ctx).apply {
            setBackgroundColor(android.graphics.Color.parseColor("#101114"))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            // "Xbox" in the user agent: Jellyfin's own controller/TV handling, and your server's
            // Xbox script (is-xbox class and its fixes) for this pop-up.
            settings.userAgentString = settings.userAgentString + " Xbox; Xbox One"
            scaleX = SCALE; scaleY = SCALE
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: android.view.View, o: android.graphics.Outline) {
                    o.setRoundRect(0, 0, view.width, view.height, radius / SCALE)
                }
            }
            clipToOutline = true
            alpha = 0f
            addJavascriptInterface(object {
                @JavascriptInterface fun play(id: String, ticks: String) = post {
                    Log.i("GhostWeb", "page wants to play $id; handing to the player")
                    (ticks.toLongOrNull() ?: 0L).let { PlayerActivity.start(context, id, it, fromStart = it == 0L) }
                    postDelayed({ if (url?.contains("#/video") == true) goBack() }, 400)
                }
            }, "GhostTV")
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView, p: Int) {
                    if (p >= 100 && view.url?.contains("ghost-boot") == false && view.alpha == 0f) {
                        view.animate().alpha(1f).setDuration(200).start(); loading.visibility = android.view.View.GONE
                    }
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, r: WebResourceRequest) = !r.url.toString().startsWith(server)
                override fun onPageCommitVisible(view: WebView, url: String?) { zoom(view) }
                override fun onPageFinished(view: WebView, url: String?) { zoom(view); view.evaluateJavascript(HANDOFF_JS, null) }
                // Jellyfin's own Home (its home icon, or Back to it) isn't wanted in here: that
                // means "go home", so the pop-up closes and you're back on Ghost TV's Home.
                // Everything else on the page (search, people, other items...) opens normally.
                override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                    val hash = url?.substringAfter('#', "") ?: return
                    if (hash == "/home" || hash.startsWith("/home?") || hash.startsWith("/home.html")) { Log.i("GhostWeb", "Jellyfin home asked for: closing"); view.post { close() } }
                }
            }
            isFocusable = true; isFocusableInTouchMode = true
        }
        root.addView(v, android.widget.FrameLayout.LayoutParams(w, h, android.view.Gravity.CENTER))
        web = v
        setContentView(root)
        boot(v)
    }


    /** Page size (Settings › Jellyfin › Pop-up page size): the TV layout is made for a full screen. */
    private fun zoom(v: WebView) {
        val z = prefs.webZoom.coerceIn(50, 100) / 100f
        v.evaluateJavascript("(function(){var s=document.getElementById('ghost-zoom')||document.createElement('style');" +
            "s.id='ghost-zoom';s.textContent='html{zoom:$z;background:#000 !important;min-height:100%}';(document.head||document.documentElement).appendChild(s);})()", null)
    }

    private fun boot(v: WebView) = kotlin.concurrent.thread {
        val sid = runCatching {
            val c = URL("$server/System/Info/Public").openConnection() as HttpURLConnection
            c.connectTimeout = 5000; c.readTimeout = 8000
            try { JSONObject(c.inputStream.bufferedReader().readText()).optString("Id") } finally { c.disconnect() }
        }.getOrNull().orEmpty()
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
        v.post { if (!closed) { v.loadDataWithBaseURL("$server/web/ghost-boot", boot, "text/html", "utf-8", null); v.requestFocus() } }
    }

    private val openedAt = android.os.SystemClock.uptimeMillis()

    // Back steps back inside the page first; the pop-up closes once there's nowhere left to go.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Opened by holding OK on a card: that press's repeats and release aren't for the page.
        if (HeldOk.swallow(event, openedAt)) return true
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP) { val w = web; if (w != null && w.canGoBack()) w.goBack() else close() }
            return true
        }
        // The remote's D-pad arrives as D-pad events; give the page the same arrow/Enter keys a
        // keyboard sends (what Jellyfin's navigation listens for, and what reached it in tests).
        val w = web
        if (w != null && event.keyCode in DPAD_KEYS && event.source and android.view.InputDevice.SOURCE_DPAD == android.view.InputDevice.SOURCE_DPAD) {
            val k = KeyEvent(event.downTime, event.eventTime, event.action, if (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER) KeyEvent.KEYCODE_ENTER else event.keyCode,
                event.repeatCount, event.metaState, android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, event.flags, android.view.InputDevice.SOURCE_KEYBOARD)
            if (!w.hasFocus()) w.requestFocus()
            return w.dispatchKeyEvent(k)
        }
        return super.dispatchKeyEvent(event)
    }

    fun close() { if (closed) return; closed = true; destroyWeb(); runCatching { dismiss() }; onClosed() }

    private fun destroyWeb() { web?.let { it.stopLoading(); (it.parent as? android.view.ViewGroup)?.removeView(it); it.destroy() }; web = null }
}

/**
 * Play on the page → Ghost TV's player. Videos on the page stay muted and hidden; when the
 * page tells the server it started playing (POST /Sessions/Playing, with item and position),
 * that goes to the native player and the page's video is stopped.
 */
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
