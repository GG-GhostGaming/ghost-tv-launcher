package online.ghostnode.tvlauncher

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipFile

/**
 * YouTube in Ghost TV's own player. SmartTube's YouTube library (stream links, sign-in, related
 * videos, SponsorBlock...) comes as a plugin file, rebuilt from each SmartTube release by our CI
 * (ytplugin/) and published as a "ytplugin-N" release. Ghost TV downloads it, checks it carries
 * Ghost TV's own signature, and loads its code in a class loader of its own (its OkHttp, Kotlin
 * and RxJava never meet ours): only a Context in and JSON text out cross, through
 * online.ghostnode.ytplugin.Entry. Updates: Settings asks first by default (or installs them
 * quietly when "Update the YouTube plugin automatically" is on).
 */
object YouTubePlugin : PluginHost("ytplugin", "GhostYouTube", "YouTube plugin") {
    /** Off the main thread: what to play for [videoId] (see Entry.play). */
    fun play(ctx: Context, videoId: String) = call(ctx, "play", videoId)
    fun details(ctx: Context, videoId: String) = call(ctx, "details", videoId)
    fun sponsor(ctx: Context, videoId: String, categories: String = "") = call(ctx, "sponsor", videoId, categories)
    fun history(ctx: Context, videoId: String, positionMs: Long) = call(ctx, "history", videoId, positionMs)
    fun failed(ctx: Context, videoId: String) = call(ctx, "failed", videoId)
    /** Plugin API 3: feeds (home, subscriptions, trending, history, search, more), ratings, settings. */
    fun browse(ctx: Context, kind: String, query: String = "") = call(ctx, "browse", kind, query)
    fun rate(ctx: Context, videoId: String, what: String) = call(ctx, "rate", videoId, what)
    fun subscribe(ctx: Context, channelId: String, on: Boolean) = call(ctx, "subscribe", channelId, on.toString())
    fun settings(ctx: Context) = call(ctx, "settings")
    fun setSetting(ctx: Context, key: String, value: Boolean = true) = call(ctx, "setSetting", key, value.toString())

    // ---- Links ---------------------------------------------------------------------------

    private val ID = Regex("^[A-Za-z0-9_-]{11}$")
    /** The video id in a YouTube link (watch, youtu.be, shorts, live, embed, vnd.youtube), or null. */
    fun videoId(link: String?): String? {
        val s = link?.trim() ?: return null
        if (ID.matches(s)) return s
        val u = runCatching { android.net.Uri.parse(s) }.getOrNull() ?: return null
        if (u.scheme == "vnd.youtube") return (u.schemeSpecificPart ?: "").substringBefore('?').takeIf { ID.matches(it) }
        val host = (u.host ?: return null).lowercase().removePrefix("www.").removePrefix("m.").removePrefix("music.")
        val seg = u.pathSegments ?: emptyList()
        val id = when {
            host == "youtu.be" -> seg.firstOrNull()
            host == "youtube.com" || host == "youtube-nocookie.com" || host.endsWith(".youtube.com") -> when (seg.firstOrNull()) {
                "watch" -> u.getQueryParameter("v")
                "shorts", "live", "embed", "v", "e" -> seg.getOrNull(1)
                else -> u.getQueryParameter("v")
            }
            else -> null
        }
        return id?.takeIf { ID.matches(it) }
    }

    /** Start time in a link (t=90, t=1m30s, start=90), ms. */
    fun startMs(link: String?): Long {
        val u = runCatching { android.net.Uri.parse(link ?: return 0) }.getOrNull() ?: return 0
        val t = u.getQueryParameter("t") ?: u.getQueryParameter("start") ?: return 0
        t.toLongOrNull()?.let { return it * 1000 }
        val m = Regex("(?:(\\d+)h)?(?:(\\d+)m)?(?:(\\d+)s)?").matchEntire(t) ?: return 0
        val (h, mi, s) = m.destructured
        return ((h.toLongOrNull() ?: 0) * 3600 + (mi.toLongOrNull() ?: 0) * 60 + (s.toLongOrNull() ?: 0)) * 1000
    }

}

/**
 * YouTube links open in Ghost TV: Android picks the app that owns youtube.com, so (through
 * Shizuku) the apps that handle those links stop being allowed to open them (nothing is
 * uninstalled or disabled) and Ghost TV is chosen for the domains. Undo puts both back.
 */
object YouTubeLinks {
    private val DOMAINS = listOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be")
    private const val PREFS = "ytplugin"

    private fun others(ctx: Context): List<String> {
        val pm = ctx.packageManager
        val out = linkedSetOf<String>()
        for (u in listOf("https://www.youtube.com/watch?v=dQw4w9WgXcQ", "https://youtu.be/dQw4w9WgXcQ")) {
            val i = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(u)).addCategory(android.content.Intent.CATEGORY_BROWSABLE)
            pm.queryIntentActivities(i, android.content.pm.PackageManager.MATCH_ALL).forEach { out += it.activityInfo.packageName }
        }
        return out.filter { it != ctx.packageName && !it.contains("browser") && it != "com.android.chrome" }
    }

    fun on(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("links", false)

    /** Returns a line for Settings. */
    fun set(ctx: Context, want: Boolean): String {
        if (!ShizukuShell.isRunning() || !ShizukuShell.hasPermission()) return "Needs Shizuku (running, with Ghost TV allowed)"
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val me = ctx.packageName
        return if (want) {
            val took = others(ctx)
            for (p in took) ShizukuShell.exec("pm set-app-links-allowed --user 0 --package $p false")
            val r = ShizukuShell.exec("pm set-app-links-user-selection --user 0 --package $me true ${DOMAINS.joinToString(" ")}")
            sp.edit().putBoolean("links", true).putStringSet("links_from", took.toSet()).apply()
            Log.i("GhostYouTube", "links to Ghost TV (from ${took.joinToString()}): $r")
            if (took.isEmpty()) "YouTube links open in Ghost TV" else "YouTube links open in Ghost TV (instead of ${took.joinToString()})"
        } else {
            for (p in sp.getStringSet("links_from", emptySet())!!) ShizukuShell.exec("pm set-app-links-allowed --user 0 --package $p true")
            ShizukuShell.exec("pm set-app-links-user-selection --user 0 --package $me false ${DOMAINS.joinToString(" ")}")
            sp.edit().putBoolean("links", false).remove("links_from").apply()
            "YouTube links open where they used to"
        }
    }
}
