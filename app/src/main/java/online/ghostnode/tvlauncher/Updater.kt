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
 */
object Updater {
    private const val TAG = "GhostUpdater"
    private const val API =
        "https://api.github.com/repos/GG-GhostGaming/ghost-tv-launcher/releases/latest"
    private const val PREFS = "updater"
    private const val KEY_LAST = "last_check"
    const val INTERVAL_MS = 20L * 60 * 1000 // every 20 min while Home is on screen

    @Volatile private var running = false

    fun maybeCheck(ctx: Context, force: Boolean = false) {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!force && now - prefs.getLong(KEY_LAST, 0) < INTERVAL_MS) return
        if (running) return
        running = true
        prefs.edit().putLong(KEY_LAST, now).apply()
        val app = ctx.applicationContext
        thread(isDaemon = true, name = "updater") {
            try { check(app) } catch (t: Throwable) { Log.w(TAG, "update check failed", t) }
            finally { running = false }
        }
    }

    private fun check(ctx: Context) {
        Log.i(TAG, "shizuku running=${ShizukuShell.isRunning()} permission=${ShizukuShell.hasPermission()}")
        val json = httpGet(API) ?: run { Log.i(TAG, "no release info"); return }
        val obj = JSONObject(json)
        val remote = obj.optString("tag_name").substringAfterLast('-').toIntOrNull() ?: return
        val current = currentVersionCode(ctx)
        Log.i(TAG, "current=$current remote=$remote")
        if (remote <= current) return

        val assets = obj.optJSONArray("assets") ?: return
        var url: String? = null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.optString("name").endsWith(".apk")) { url = a.optString("browser_download_url"); break }
        }
        val apk = download(ctx, url ?: return) ?: return

        if (!sameSigner(ctx, apk)) {
            Log.w(TAG, "downloaded APK is signed with a different key; refusing to install")
            apk.delete(); return
        }

        if (ShizukuShell.hasPermission()) {
            Log.i(TAG, "installing build $remote via Shizuku")
            if (ShizukuShell.installApk(apk, relaunch = ctx.packageName + "/.MainActivity")) { apk.delete(); return }
            Log.w(TAG, "Shizuku install failed, falling back to system installer")
        }
        installWithPrompt(ctx, apk)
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
            val out = File(ctx.cacheDir, "update.apk")
            c.inputStream.use { input -> out.outputStream().use { input.copyTo(it) } }
            return out
        } finally { c.disconnect() }
    }

    private fun signerDigests(pi: PackageInfo?): Set<String> {
        val sigs = pi?.signingInfo?.apkContentsSigners ?: return emptySet()
        val md = MessageDigest.getInstance("SHA-256")
        return sigs.map { s -> md.digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
    }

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
