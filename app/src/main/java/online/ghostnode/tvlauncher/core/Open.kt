package online.ghostnode.tvlauncher.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import online.ghostnode.tvlauncher.PlayerActivity
import online.ghostnode.tvlauncher.QuickPanelActivity
import online.ghostnode.tvlauncher.SystemActions
import online.ghostnode.tvlauncher.YouTubeLinkActivity
import online.ghostnode.tvlauncher.YtMusic

/** Opening things on the TV. All safe to call from any thread. */
object Open {
    /**
     * Starts [i] (in its own task). The one place that does: false, and a line in the log, when
     * nothing opens it. Pass the screen you're on as [from] so Android animates from it.
     */
    fun start(i: Intent, from: Context = Ghost.app): Boolean =
        runCatching { from.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }
            .onFailure { android.util.Log.w("GhostOpen", "couldn't open $i", it) }.getOrDefault(false)

    /** What opens [pkg]: its TV entry, else its ordinary one; null when it has neither. */
    fun launchIntent(pkg: String): Intent? = Ghost.app.packageManager.let { it.getLeanbackLaunchIntentForPackage(pkg) ?: it.getLaunchIntentForPackage(pkg) }

    /** A YouTube video in Ghost TV's player. */
    fun youtube(videoId: String, startMs: Long = 0) = PlayerActivity.startYouTube(Ghost.app, videoId, startMs)

    /** A music.youtube.com link in Ghost TV's YouTube Music player. */
    fun music(link: String) = start(Intent(Ghost.app, YouTubeLinkActivity::class.java).setAction(Intent.ACTION_VIEW).setData(Uri.parse(link)))

    /** Any link: YouTube Music and YouTube in Ghost TV, anything else in whatever app opens it. */
    fun link(url: String): Boolean = when {
        YtMusic.link(url) != null -> music(url)
        else -> start(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    /** An installed app by package name. */
    fun app(pkg: String, from: Context = Ghost.app): Boolean = launchIntent(pkg)?.let { start(it, from) } ?: false

    /** Home, where it was left. */
    fun home(from: Context = Ghost.app) = start(homeIntent().addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT), from)

    /**
     * Ghost TV's Home as the TV itself opens it. Named by its class instead, Android keeps it
     * apart from the TV's Home, and two whole Homes run, one unseen (seen in build 225).
     */
    fun homeIntent() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(Ghost.app.packageName)

    /** One of Home's tabs ("Settings", "Apps"...), and a page in Settings. */
    fun homeTab(tab: String, settingsPage: String? = null, from: Context = Ghost.app) = start(homeIntent()
        .putExtra("tab", tab).apply { settingsPage?.let { putExtra("settings_page", it) } }
        .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT), from)

    fun quickPanel() = QuickPanelActivity.open(Ghost.app)
    fun settings() = SystemActions.openSettings(Ghost.app)
}
