package online.ghostnode.tvlauncher

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.concurrent.thread

/**
 * Self-updater. Reads the latest GitHub Release (repo must be public), and if
 * its build number is newer and the APK is signed with the same key as the
 * running app, installs it: silently through Shizuku when available,
 * otherwise through the system installer prompt. Never destructive: any
 * failure means "do nothing".
 *
 * On its own it only installs while the TV is off (installing restarts Ghost TV): with the TV
 * on it downloads and waits. "Check for updates" installs right away.
 */
object Updater {
    private const val TAG = "GhostUpdater"
    private const val API =
        "https://api.github.com/repos/GG-GhostGaming/ghost-tv-launcher/releases/latest"
    private const val PREFS = "updater"
    private const val KEY_LAST = "last_check"
    const val INTERVAL_MS = 20L * 60 * 1000 // every 20 min while Home is on screen

    private const val OFF_FOR_MS = 2L * 60 * 1000 // not when the TV is only off for a moment

    @Volatile private var running = false
    private var watching = false
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    private fun tvOn(ctx: Context) = ctx.getSystemService(android.os.PowerManager::class.java)?.isInteractive != false

    /** Updates while the TV is off: 2 minutes after it went off, then every 20. */
    fun watchOff(ctx: Context) {
        if (watching) return
        watching = true
        val app = ctx.applicationContext
        val whileOff = object : Runnable {
            override fun run() { if (tvOn(app)) return; maybeCheck(app, off = true); main.postDelayed(this, INTERVAL_MS) }
        }
        online.ghostnode.tvlauncher.core.Events.awake.watch("Updater", now = true) { on ->
            main.removeCallbacks(whileOff)
            if (!on) main.postDelayed(whileOff, OFF_FOR_MS)
        }
    }

    /** Automatic checks (Settings). "Check for updates" still works with them off. */
    fun autoOn(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("auto", true)
    fun setAuto(ctx: Context, on: Boolean) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("auto", on).apply()
    /** What the last check found, for Settings ("Up to date · 4:38"). */
    fun lastResult(ctx: Context): String = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("result", null) ?: "Not checked yet"
    private fun result(ctx: Context, s: String) {
        val t = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date())
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("result", "$s · $t").apply()
        Log.i(TAG, s)
    }

    fun maybeCheck(ctx: Context, force: Boolean = false, off: Boolean = false) {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!force && !autoOn(ctx)) return
        val now = System.currentTimeMillis()
        if (!force && !off && now - prefs.getLong(KEY_LAST, 0) < INTERVAL_MS) return
        if (running) return
        running = true
        prefs.edit().putLong(KEY_LAST, now).apply()
        val app = ctx.applicationContext
        thread(isDaemon = true, name = "updater") {
            // Asleep, the TV may otherwise stop halfway.
            val awake = app.getSystemService(android.os.PowerManager::class.java)?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "ghost:update")
            awake?.acquire(5 * 60 * 1000L)
            try { check(app, force) } catch (t: Throwable) { Log.w(TAG, "update check failed", t); result(app, "Check failed: ${t.javaClass.simpleName}") }
            finally { running = false }
            // The YouTube plugin, once installed: installs quietly if you turned that on,
            // otherwise says once per new build that there's one (Settings › YouTube installs it).
            if (YouTubePlugin.installedCode(app) > 0) runCatching {
                val r = YouTubePlugin.check(app)
                Log.i(TAG, "youtube plugin: $r")
                val p = YouTubePlugin.pending(app)
                val sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                if (p != null && tvOn(app) && sp.getInt("yt_told", 0) != p.first) {
                    sp.edit().putInt("yt_told", p.first).apply()
                    val from = YouTubePlugin.installedName(app) ?: "build ${YouTubePlugin.installedCode(app)}"
                    HeadsUp.notice("Plugin update available", "YouTube plugin\n$from  →  ${p.second}",
                        "Settings › YouTube to update, or turn on auto-update")
                }
            }.onFailure { Log.w(TAG, "youtube plugin check", it) }
            runCatching { awake?.release() }
        }
    }

    private fun file(ctx: Context) = File(ctx.cacheDir, "update.apk")
    /** The build waiting in the cache (0 = none, or only half of one). */
    @Suppress("DEPRECATION")
    private fun waiting(ctx: Context) = file(ctx).takeIf { it.exists() }?.let { ctx.packageManager.getPackageArchiveInfo(it.path, 0)?.versionCode } ?: 0

    private fun check(ctx: Context, now: Boolean) {
        Log.i(TAG, "shizuku running=${ShizukuShell.isRunning()} permission=${ShizukuShell.hasPermission()}")
        val json = runCatching { httpGet(API) }.onFailure { Log.i(TAG, "GitHub: $it") }.getOrNull() ?: run {
            // No network while off (Low Power Standby): what was downloaded earlier can still go in.
            val have = waiting(ctx)
            if (have > currentVersionCode(ctx)) install(ctx, file(ctx), have, now) else result(ctx, "Couldn't reach GitHub")
            return
        }
        val obj = JSONObject(json)
        // Ghost TV's own builds only ("build-N"); YouTube plugin releases ("ytplugin-N") aren't apps.
        val tag = obj.optString("tag_name")
        if (!tag.startsWith("build-")) { result(ctx, "Latest release ($tag) isn't a Ghost TV build"); return }
        val remote = tag.removePrefix("build-").toIntOrNull() ?: run { result(ctx, "No build number on the latest release"); return }
        val current = currentVersionCode(ctx)
        Log.i(TAG, "current=$current remote=$remote")
        if (remote <= current) { result(ctx, "Up to date (build $current)"); return }

        val assets = obj.optJSONArray("assets") ?: return
        var url: String? = null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            val n = a.optString("name")
            if (n.startsWith("ghost-tv-launcher") && n.endsWith(".apk")) { url = a.optString("browser_download_url"); break }
        }
        val apk = if (waiting(ctx) == remote) file(ctx) else download(ctx, url ?: run { result(ctx, "Build $remote has no APK yet"); return }) ?: run { result(ctx, "Download of build $remote failed"); return }
        install(ctx, apk, remote, now)
    }

    private fun install(ctx: Context, apk: File, remote: Int, now: Boolean) {
        if (!sameSigner(ctx, apk)) {
            result(ctx, "Build $remote is signed with another key: not installed")
            apk.delete(); return
        }

        if (ShizukuShell.isRunning() && ShizukuShell.hasPermission()) {
            // Asked at the last moment: you may just have turned the TV on.
            if (!now && tvOn(ctx)) { result(ctx, "Build $remote is ready, goes in when the TV is off"); return }
            result(ctx, "Installing build $remote")
            if (ShizukuShell.installApk(apk, relaunch = ctx.packageName + "/.MainActivity")) { apk.delete(); return }
            if (!now) { result(ctx, "Build $remote: install failed"); return }
            result(ctx, "Build $remote: silent install failed, asked the system installer")
        }
        if (now || tvOn(ctx)) installWithPrompt(ctx, apk)
    }

    @Suppress("DEPRECATION")
    private fun currentVersionCode(ctx: Context): Long {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
    }

    private fun httpGet(u: String): String? {
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 8000
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("User-Agent", "ghost-tv-launcher")
        return try {
            if (c.responseCode == 200) c.inputStream.bufferedReader().readText() else {
                Log.i(TAG, "GET $u -> ${c.responseCode}"); null
            }
        } finally { c.disconnect() }
    }

    private fun download(ctx: Context, u: String): File? {
        val c = URL(u).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "ghost-tv-launcher")
        c.connectTimeout = 10000; c.readTimeout = 30000
        try {
            if (c.responseCode != 200) return null
            val out = file(ctx)
            c.inputStream.use { input -> out.outputStream().use { input.copyTo(it) } }
            return out
        } finally { c.disconnect() }
    }

    private fun signerDigests(pi: PackageInfo?): Set<String> {
        val sigs = pi?.signingInfo?.apkContentsSigners ?: return emptySet()
        val md = MessageDigest.getInstance("SHA-256")
        return sigs.map { s -> md.digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
    }

    /** [apk] carries Ghost TV's own signature (the YouTube plugin is checked the same way). */
    fun signedLikeUs(ctx: Context, apk: File) = runCatching { sameSigner(ctx, apk) }.getOrDefault(false)

    private fun sameSigner(ctx: Context, apk: File): Boolean {
        val pm = ctx.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val mine = signerDigests(pm.getPackageInfo(ctx.packageName, flags))
        val theirs = signerDigests(pm.getPackageArchiveInfo(apk.path, flags))
        return mine.isNotEmpty() && mine == theirs
    }

    private fun installWithPrompt(ctx: Context, apk: File) {
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            Log.w(TAG, "REQUEST_INSTALL_PACKAGES not allowed; skipping"); return
        }
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            s.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }; s.fsync(out)
            }
            val cb = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val pi = PendingIntent.getActivity(ctx, id, cb, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            s.commit(pi.intentSender)
        }
    }
}
