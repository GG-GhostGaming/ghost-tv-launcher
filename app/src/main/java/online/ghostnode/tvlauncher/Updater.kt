package online.ghostnode.tvlauncher

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

object Updater {
    private const val API =
        "https://api.github.com/repos/GG-GhostGaming/ghost-tv-launcher/releases/latest"

    fun checkInBackground(ctx: Context) {
        thread(isDaemon = true) {
            try {
                val json = httpGet(API) ?: return@thread
                val obj = JSONObject(json)
                val tag = obj.optString("tag_name")
                val remote = tag.substringAfterLast('-').toIntOrNull() ?: return@thread
                @Suppress("DEPRECATION")
                val current = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionCode
                if (remote <= current) return@thread
                val assets = obj.optJSONArray("assets") ?: return@thread
                var url: String? = null
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.optString("name").endsWith(".apk")) {
                        url = a.optString("browser_download_url"); break
                    }
                }
                val dl = url ?: return@thread
                val apk = download(ctx, dl) ?: return@thread
                install(ctx, apk)
            } catch (_: Exception) {}
        }
    }

    private fun httpGet(u: String): String? {
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 8000
        c.setRequestProperty("Accept", "application/vnd.github+json")
        return if (c.responseCode == 200) c.inputStream.bufferedReader().readText() else null
    }

    private fun download(ctx: Context, u: String): File? {
        val c = URL(u).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true
        if (c.responseCode != 200) return null
        val out = File(ctx.cacheDir, "update.apk")
        c.inputStream.use { input -> out.outputStream().use { input.copyTo(it) } }
        return out
    }

    private fun install(ctx: Context, apk: File) {
        val uri: Uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", apk)
        val i = Intent(Intent.ACTION_VIEW)
        i.setDataAndType(uri, "application/vnd.android.package-archive")
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(i)
    }
}
