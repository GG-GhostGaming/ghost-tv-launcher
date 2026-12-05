package online.ghostnode.tvlauncher

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Your Jellyfin server's own web pages (series, seasons, collections, libraries) in a bare
 * WebView, signed in with Ghost TV's Jellyfin login and in Jellyfin's TV layout.
 *
 * Kept light: plain WebView, no Compose, its own process (":web") that's killed when you
 * leave, so none of it stays in the launcher's memory. Pressing play on the page hands the
 * video to Ghost TV's own player (the page's player never gets going).
 */
class JellyfinWebActivity : ComponentActivity() {
    companion object {
        private const val TAG = "GhostWeb"

        /** Details page of an item (series, season, movie, collection...). */
        fun details(ctx: Context, id: String) = open(ctx, "#/details?id=$id")

        /** A library, in the page Jellyfin uses for its kind. */
        fun library(ctx: Context, id: String, collectionType: String) = open(ctx, when (collectionType) {
            "tvshows" -> "#/tv?topParentId=$id&collectionType=tvshows"
            "movies" -> "#/movies?topParentId=$id&collectionType=movies"
            "music" -> "#/music?topParentId=$id&collectionType=music"
            else -> "#/list?parentId=$id"
        })

        private fun open(ctx: Context, route: String) = ctx.startActivity(Intent(ctx, JellyfinWebActivity::class.java)
            .putExtra("route", route).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

        /** Types the player can't play directly: these open the web page instead. */
        val BROWSE_TYPES = setOf("Series", "Season", "BoxSet", "Folder", "CollectionFolder", "Playlist", "MusicAlbum", "MusicArtist", "Person", "Studio", "Genre")
    }

    private var web: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        // Own process, own WebView data (the Smart Home tab uses WebView in the main process).
        runCatching { WebView.setDataDirectorySuffix("jellyfin") }
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this)
        val server = prefs.jfServer.trimEnd('/')
        val route = intent.getStringExtra("route") ?: return finish()
        if (server.isBlank() || prefs.jfToken.isBlank()) return finish()

        val v = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            addJavascriptInterface(object {
                @JavascriptInterface fun play(id: String, ticks: String) = runOnUiThread {
                    Log.i(TAG, "page wants to play $id at $ticks; handing to the player")
                    PlayerActivity.start(this@JellyfinWebActivity, id, ticks.toLongOrNull() ?: 0L)
                    // Leave the page's video screen, so Back from the player lands on the details again.
                    web?.postDelayed({ web?.takeIf { it.url?.contains("#/video") == true }?.goBack() }, 400)
                }
            }, "GhostTV")
            webViewClient = object : WebViewClient() {
                // Only your server inside; nothing else navigates here.
                override fun shouldOverrideUrlLoading(view: WebView, r: WebResourceRequest) =
                    !r.url.toString().startsWith(server)
                override fun onPageFinished(view: WebView, url: String?) { view.evaluateJavascript(HANDOFF_JS, null) }
            }
        }
        web = v
        setContentView(v)

        thread {
            // The page's stored login needs the server's id.
            val serverId = runCatching {
                val c = URL("$server/System/Info/Public").openConnection() as HttpURLConnection
                c.connectTimeout = 5000; c.readTimeout = 8000
                try { JSONObject(c.inputStream.bufferedReader().readText()).optString("Id") } finally { c.disconnect() }
            }.getOrNull().orEmpty()
            val creds = JSONObject().put("Servers", org.json.JSONArray().put(JSONObject()
                .put("Id", serverId).put("ManualAddress", server).put("LastConnectionMode", 2)
                .put("AccessToken", prefs.jfToken).put("UserId", prefs.jfUserId)
                .put("DateLastAccessed", System.currentTimeMillis()))).toString()
            val target = "$server/web/index.html$route" + (if (serverId.isNotBlank()) "&serverId=$serverId" else "")
            // A tiny page on the server's origin writes the login + TV layout into its storage,
            // then replaces itself with the real page (so Back never comes back to it).
            val boot = "<html><body style='background:#000'><script>" +
                "localStorage.setItem('jellyfin_credentials'," + JSONObject.quote(creds) + ");" +
                "localStorage.setItem('_deviceId2'," + JSONObject.quote(prefs.deviceId) + ");" +
                "localStorage.setItem('layout','tv');" +
                "location.replace(" + JSONObject.quote(target) + ");</script></body></html>"
            runOnUiThread { if (!isFinishing) v.loadDataWithBaseURL("$server/web/ghost-boot", boot, "text/html", "utf-8", null) }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val w = web
        if (event.keyCode == KeyEvent.KEYCODE_BACK && w != null) {
            if (event.action == KeyEvent.ACTION_UP) { if (w.canGoBack()) w.goBack() else finish() }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        web?.let { (it.parent as? android.view.ViewGroup)?.removeView(it); it.destroy() }
        web = null
        super.onDestroy()
        // Give all of the WebView's memory back.
        if (isFinishing) android.os.Process.killProcess(android.os.Process.myPid())
    }
}

/**
 * Play on the page → Ghost TV's player. Videos on the page stay muted and hidden; when the
 * page tells the server it started playing (POST /Sessions/Playing, with item and position),
 * that's handed to the native player and the page's video is stopped.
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
