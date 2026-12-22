package online.ghostnode.tvlauncher.core

import android.content.Intent
import android.net.Uri
import online.ghostnode.tvlauncher.MainActivity
import online.ghostnode.tvlauncher.PlayerActivity
import online.ghostnode.tvlauncher.QuickPanelActivity
import online.ghostnode.tvlauncher.SystemActions
import online.ghostnode.tvlauncher.YouTubeLinkActivity
import online.ghostnode.tvlauncher.YtMusic

/** Opening things on the TV. All safe to call from any thread. */
object Open {
    private fun go(i: Intent): Boolean = runCatching { Ghost.app.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)

    /** A YouTube video in Ghost TV's player. */
    fun youtube(videoId: String, startMs: Long = 0) = PlayerActivity.startYouTube(Ghost.app, videoId, startMs)

    /** A music.youtube.com link in Ghost TV's YouTube Music player. */
    fun music(link: String) = go(Intent(Ghost.app, YouTubeLinkActivity::class.java).setAction(Intent.ACTION_VIEW).setData(Uri.parse(link)))

    /** Any link: YouTube Music and YouTube in Ghost TV, anything else in whatever app opens it. */
    fun link(url: String): Boolean = when {
        YtMusic.link(url) != null -> music(url)
        else -> go(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    /** An installed app by package name. */
    fun app(pkg: String): Boolean = Ghost.app.packageManager.let { pm ->
        (pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg))?.let { go(it) } ?: false
    }

    fun home() = go(Intent(Ghost.app, MainActivity::class.java))
    fun quickPanel() = QuickPanelActivity.open(Ghost.app)
    fun settings() = SystemActions.openSettings(Ghost.app)
}
