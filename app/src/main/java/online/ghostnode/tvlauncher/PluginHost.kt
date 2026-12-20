package online.ghostnode.tvlauncher

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipFile

/**
 * A plugin built from SmartTube's YouTube library by Ghost TV's CI and published as "<tag>-N"
 * releases (ytplugin: YouTube, ymplugin: YouTube Music). Ghost TV downloads it, checks it
 * carries Ghost TV's own signature, and loads its code in a class loader of its own: only a
 * Context in and JSON text out cross, through online.ghostnode.ytplugin.Entry. Updates: Settings
 * asks first by default (or installs them quietly when automatic updates are on).
 *
 * [space]: where the plugin's library keeps its account and settings. Null: the plain place
 * (the YouTube plugin's, so both plugins share one sign-in); a name: a place of its own.
 */
open class PluginHost(val tag: String, protected val logTag: String, val label: String) {
    private val releases = "https://api.github.com/repos/GG-GhostGaming/ghost-tv-launcher/releases?per_page=100&page="

    @Volatile private var entry: Class<*>? = null
    @Volatile private var loadedKey = ""
    private val lock = Any()

    protected open fun space(ctx: Context): String? = null

    private fun dir(ctx: Context) = File(ctx.filesDir, tag).apply { mkdirs() }
    private fun prefs(ctx: Context) = ctx.getSharedPreferences(tag, Context.MODE_PRIVATE)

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

    /** Loads the installed plugin (once per build and account place). Null when there's none, or it won't load. */
    private fun load(ctx: Context): Class<*>? {
        val code = installedCode(ctx)
        val sp = space(ctx)
        val key = "$code/${sp ?: ""}"
        entry?.let { if (loadedKey == key) return it }
        synchronized(lock) {
            entry?.let { if (loadedKey == key) return it }
            if (code == 0) return null
            val f = apk(ctx, code); if (!f.exists()) return null
            return runCatching {
                val libs = File(dir(ctx), "lib-$code")
                if (!libs.exists()) extractLibs(f, libs)
                // A new class loader each time: its statics (the library's account) start fresh.
                val cl = dalvik.system.DexClassLoader(f.path, File(ctx.codeCacheDir, "$tag-$code-${sp ?: "main"}").apply { mkdirs() }.path,
                    libs.path, Context::class.java.classLoader)   // the framework only: nothing of ours
                val c = cl.loadClass("online.ghostnode.ytplugin.Entry")
                val r = JSONObject(if (sp == null) c.getMethod("init", Context::class.java, String::class.java).invoke(null, ctx.applicationContext, f.path) as String
                    else c.getMethod("initSpace", Context::class.java, String::class.java, String::class.java).invoke(null, ctx.applicationContext, f.path, sp) as String)
                if (r.has("error")) error(r.getString("error"))
                Log.i(logTag, "plugin $code loaded${sp?.let { " (own account: $it)" } ?: ""}: ${r.optString("version")} (api ${r.optInt("api")})")
                entry = c; loadedKey = key; c
            }.onFailure { Log.w(logTag, "plugin $code won't load", it) }.getOrNull()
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

    fun call(ctx: Context, name: String, vararg args: Any?): JSONObject {
        val c = load(ctx) ?: return JSONObject().put("error", "The $label isn't installed")
        return runCatching {
            val types = args.map { when (it) { is Long -> Long::class.javaPrimitiveType!!; else -> String::class.java } }.toTypedArray()
            JSONObject(c.getMethod(name, *types).invoke(null, *args) as String)
        }.getOrElse { JSONObject().put("error", "${it.javaClass.simpleName}: ${it.cause?.message ?: it.message}") }
    }

    val available get() = entry != null
    fun ready(ctx: Context) = load(ctx) != null
    /** The loaded plugin has [method] (older plugins lack newer calls). */
    fun has(ctx: Context, method: String) = load(ctx)?.methods?.any { it.name == method } == true

    fun signInStart(ctx: Context) = call(ctx, "signInStart")
    fun signInState(ctx: Context) = call(ctx, "signInState")
    fun signOut(ctx: Context) = call(ctx, "signOut")
    /** Plugin API 4: a signed YouTube / YouTube Music API request (the token stays in the plugin). */
    fun raw(ctx: Context, url: String, body: String) = call(ctx, "raw", url, body)

    // ---- Updates -------------------------------------------------------------------------

    /** The newest release of this plugin: (code, name, apk url). */
    private fun latest(): Triple<Int, String, String>? {
        // App builds are published far more often: look a few pages back for the plugin's newest.
        for (page in 1..3) latestOn(page)?.let { return it }
        return null
    }

    private fun latestOn(page: Int): Triple<Int, String, String>? {
        val c = URL(releases + page).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 10000
        c.setRequestProperty("Accept", "application/vnd.github+json"); c.setRequestProperty("User-Agent", "ghost-tv-launcher")
        val body = try { if (c.responseCode != 200) return null; c.inputStream.bufferedReader().readText() } finally { c.disconnect() }
        val arr = org.json.JSONArray(body)
        for (i in 0 until arr.length()) {
            val r = arr.getJSONObject(i)
            val t = r.optString("tag_name"); if (!t.startsWith("$tag-")) continue
            val code = t.removePrefix("$tag-").toIntOrNull() ?: continue
            val assets = r.optJSONArray("assets") ?: continue
            for (j in 0 until assets.length()) {
                val a = assets.getJSONObject(j)
                if (a.optString("name").endsWith(".apk")) return Triple(code, r.optString("name", t), a.optString("browser_download_url"))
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
            val (code, name, url) = latest() ?: return "Couldn't reach GitHub (or no $label published yet)"
            val have = installedCode(ctx)
            if (code <= have) return "Up to date (${installedName(ctx) ?: "build $have"})"
            if (have != 0 && !install && !autoUpdate(ctx)) {
                prefs(ctx).edit().putInt("pending", code).putString("pendingName", name).apply()
                return "Update ready: $name"
            }
            return installFrom(ctx, code, name, url)
        } catch (t: Throwable) { Log.w(logTag, "check", t); return "Check failed: ${t.javaClass.simpleName}" }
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
        if (!Updater.signedLikeUs(ctx, tmp)) { tmp.delete(); Log.w(logTag, "plugin $code: not our signature"); return "Not installed: $name isn't signed by Ghost TV" }
        val f = apk(ctx, code)
        f.delete(); tmp.renameTo(f)
        f.setWritable(false, false); f.setReadOnly()   // Android 14 refuses to load writable code
        val old = installedCode(ctx)
        prefs(ctx).edit().putInt("code", code).putString("name", name).remove("pending").remove("pendingName").apply()
        // Older files go (the one running keeps its classes in memory until Ghost TV restarts).
        dir(ctx).listFiles()?.forEach { if (it.name != f.name && it.name != "lib-$code" && it.name != "plugin-$old.apk" && it.name != "lib-$old") it.deleteRecursively() }
        Log.i(logTag, "plugin $name installed (was $old)")
        return "Installed $name"
    }
}
