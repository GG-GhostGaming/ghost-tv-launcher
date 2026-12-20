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
object YouTubePlugin {
    private const val TAG = "GhostYouTube"
    private const val RELEASES = "https://api.github.com/repos/GG-GhostGaming/ghost-tv-launcher/releases?per_page=40"
    private const val PREFS = "ytplugin"

    @Volatile private var entry: Class<*>? = null
    @Volatile private var loadedCode = 0
    private val lock = Any()

    private fun dir(ctx: Context) = File(ctx.filesDir, "ytplugin").apply { mkdirs() }
    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Installed plugin build (0: none). */
    fun installedCode(ctx: Context) = prefs(ctx).getInt("code", 0)
    fun installedName(ctx: Context) = prefs(ctx).getString("name", null)
    fun autoUpdate(ctx: Context) = prefs(ctx).getBoolean("auto", false)
    fun setAutoUpdate(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("auto", on).apply()
    /** A newer plugin found by the last check, waiting for your OK: (code, name). */
    fun pending(ctx: Context): Pair<Int, String>? = prefs(ctx).getInt("pending", 0).takeIf { it > installedCode(ctx) }
        ?.let { it to (prefs(ctx).getString("pendingName", null) ?: "build $it") }

    private fun apk(ctx: Context, code: Int) = File(dir(ctx), "plugin-$code.apk")

    // ---- Calls --------------------------------------------------------------------------

    /** Loads the installed plugin (once). Null when there's none, or it won't load. */
    private fun load(ctx: Context): Class<*>? {
        entry?.let { if (loadedCode == installedCode(ctx)) return it }
        synchronized(lock) {
            entry?.let { if (loadedCode == installedCode(ctx)) return it }
            val code = installedCode(ctx); if (code == 0) return null
            val f = apk(ctx, code); if (!f.exists()) return null
            return runCatching {
                val libs = File(dir(ctx), "lib-$code")
                if (!libs.exists()) extractLibs(f, libs)
                val cl = dalvik.system.DexClassLoader(f.path, File(ctx.codeCacheDir, "ytplugin-$code").apply { mkdirs() }.path,
                    libs.path, Context::class.java.classLoader)   // the framework only: nothing of ours
                val c = cl.loadClass("online.ghostnode.ytplugin.Entry")
                val r = JSONObject(c.getMethod("init", Context::class.java, String::class.java).invoke(null, ctx.applicationContext, f.path) as String)
                if (r.has("error")) error(r.getString("error"))
                Log.i(TAG, "plugin $code loaded: ${r.optString("version")} (api ${r.optInt("api")})")
                entry = c; loadedCode = code; c
            }.onFailure { Log.w(TAG, "plugin $code won't load", it) }.getOrNull()
        }
    }

    /** Native code (SmartTube's JS engine) for this TV's CPU, out of the plugin file. */
    private fun extractLibs(apk: File, out: File) {
        val tmp = File(out.path + ".tmp").apply { deleteRecursively(); mkdirs() }
        val abis = android.os.Build.SUPPORTED_ABIS.toList()
        ZipFile(apk).use { z ->
            val all = z.entries().toList().filter { it.name.startsWith("lib/") && it.name.endsWith(".so") }
            val abi = abis.firstOrNull { a -> all.any { it.name.startsWith("lib/$a/") } } ?: return@use
            for (e in all.filter { it.name.startsWith("lib/$abi/") }) {
                File(tmp, e.name.substringAfterLast('/')).outputStream().use { o -> z.getInputStream(e).use { it.copyTo(o) } }
            }
        }
        tmp.renameTo(out)
    }

    private fun call(ctx: Context, name: String, vararg args: Any?): JSONObject {
        val c = load(ctx) ?: return JSONObject().put("error", "The YouTube plugin isn't installed")
        return runCatching {
            val types = args.map { when (it) { is Long -> Long::class.javaPrimitiveType!!; else -> String::class.java } }.toTypedArray()
            JSONObject(c.getMethod(name, *types).invoke(null, *args) as String)
        }.getOrElse { JSONObject().put("error", "${it.javaClass.simpleName}: ${it.cause?.message ?: it.message}") }
    }

    val available get() = entry != null
    fun ready(ctx: Context) = load(ctx) != null

    /** Off the main thread: what to play for [videoId] (see Entry.play). */
    fun play(ctx: Context, videoId: String) = call(ctx, "play", videoId)
    fun details(ctx: Context, videoId: String) = call(ctx, "details", videoId)
    fun sponsor(ctx: Context, videoId: String, categories: String = "") = call(ctx, "sponsor", videoId, categories)
    fun history(ctx: Context, videoId: String, positionMs: Long) = call(ctx, "history", videoId, positionMs)
    fun failed(ctx: Context, videoId: String) = call(ctx, "failed", videoId)
    /** The loaded plugin has [method] (older plugins lack newer calls). */
    fun has(ctx: Context, method: String) = load(ctx)?.methods?.any { it.name == method } == true
    fun signInStart(ctx: Context) = call(ctx, "signInStart")
    fun signInState(ctx: Context) = call(ctx, "signInState")
    fun signOut(ctx: Context) = call(ctx, "signOut")
    /** Plugin API 3: feeds (home, subscriptions, trending, history, search, more), ratings, settings. */
    fun browse(ctx: Context, kind: String, query: String = "") = call(ctx, "browse", kind, query)
    fun rate(ctx: Context, videoId: String, what: String) = call(ctx, "rate", videoId, what)
    fun subscribe(ctx: Context, channelId: String, on: Boolean) = call(ctx, "subscribe", channelId, on.toString())
    fun settings(ctx: Context) = call(ctx, "settings")
    /** Plugin API 4: a signed YouTube / YouTube Music API request (the token stays in the plugin). */
    fun raw(ctx: Context, url: String, body: String) = call(ctx, "raw", url, body)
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

    // ---- Updates -------------------------------------------------------------------------

    /** The newest plugin release: (code, name, apk url). */
    private fun latest(): Triple<Int, String, String>? {
        val c = URL(RELEASES).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 10000
        c.setRequestProperty("Accept", "application/vnd.github+json"); c.setRequestProperty("User-Agent", "ghost-tv-launcher")
        val body = try { if (c.responseCode != 200) return null; c.inputStream.bufferedReader().readText() } finally { c.disconnect() }
        val arr = org.json.JSONArray(body)
        for (i in 0 until arr.length()) {
            val r = arr.getJSONObject(i)
            val tag = r.optString("tag_name"); if (!tag.startsWith("ytplugin-")) continue
            val code = tag.removePrefix("ytplugin-").toIntOrNull() ?: continue
            val assets = r.optJSONArray("assets") ?: continue
            for (j in 0 until assets.length()) {
                val a = assets.getJSONObject(j)
                if (a.optString("name").endsWith(".apk")) return Triple(code, r.optString("name", tag), a.optString("browser_download_url"))
            }
        }
        return null
    }

    @Volatile private var checking = false

    /**
     * Looks for a newer plugin. Installs it when there's none yet, when [install] is true, or
     * with automatic updates on; otherwise keeps it as [pending] for Settings / the prompt.
     * Returns a line for Settings.
     */
    fun check(ctx: Context, install: Boolean = false): String {
        if (checking) return "Already checking"
        checking = true
        try {
            val (code, name, url) = latest() ?: return "Couldn't reach GitHub"
            val have = installedCode(ctx)
            if (code <= have) return "Up to date (${installedName(ctx) ?: "build $have"})"
            if (have != 0 && !install && !autoUpdate(ctx)) {
                prefs(ctx).edit().putInt("pending", code).putString("pendingName", name).apply()
                return "Update ready: $name"
            }
            return installFrom(ctx, code, name, url)
        } catch (t: Throwable) { Log.w(TAG, "check", t); return "Check failed: ${t.javaClass.simpleName}" }
        finally { checking = false }
    }

    private fun installFrom(ctx: Context, code: Int, name: String, url: String): String {
        val tmp = File(dir(ctx), "download.apk")
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true; c.connectTimeout = 10000; c.readTimeout = 60000
        c.setRequestProperty("User-Agent", "ghost-tv-launcher")
        try {
            if (c.responseCode != 200) return "Download failed (${c.responseCode})"
            c.inputStream.use { i -> tmp.outputStream().use { i.copyTo(it) } }
        } finally { c.disconnect() }
        // Only code signed with Ghost TV's own key runs inside Ghost TV.
        if (!Updater.signedLikeUs(ctx, tmp)) { tmp.delete(); Log.w(TAG, "plugin $code: not our signature"); return "Not installed: $name isn't signed by Ghost TV" }
        val f = apk(ctx, code)
        f.delete(); tmp.renameTo(f)
        f.setWritable(false, false); f.setReadOnly()   // Android 14 refuses to load writable code
        val old = installedCode(ctx)
        prefs(ctx).edit().putInt("code", code).putString("name", name).remove("pending").remove("pendingName").apply()
        // Older files go (the one running keeps its classes in memory until Ghost TV restarts).
        dir(ctx).listFiles()?.forEach { if (it.name != f.name && it.name != "lib-$code" && it.name != "plugin-$old.apk" && it.name != "lib-$old") it.deleteRecursively() }
        Log.i(TAG, "plugin $name installed (was $old)")
        return "Installed $name"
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
