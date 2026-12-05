package online.ghostnode.tvlauncher

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap

data class AppEntry(
    val pkg: String,
    val label: String,
    val icon: ImageBitmap,
    val banner: ImageBitmap?,
    val launch: Intent,
)

/** Loads launchable apps once and caches bitmaps (decoded at display size). */
object Apps {
    private val cache = HashMap<String, AppEntry>()

    private fun Drawable.bmp(w: Int, h: Int): ImageBitmap =
        toBitmap(w, h, Bitmap.Config.ARGB_8888).asImageBitmap()

    /** Blocking; call from a background dispatcher. */
    fun load(ctx: Context): List<AppEntry> {
        val pm = ctx.packageManager
        val seen = HashSet<String>()
        val out = ArrayList<AppEntry>()
        for (cat in listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)) {
            for (ri in pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(cat), 0)) {
                val pkg = ri.activityInfo.packageName
                if (pkg == ctx.packageName || !seen.add(pkg)) continue
                val cached = cache[pkg]
                if (cached != null) { out.add(cached); continue }
                val launch = pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg) ?: continue
                val ai = ri.activityInfo.applicationInfo
                val banner = (ri.activityInfo.loadBanner(pm) ?: ai.loadBanner(pm))?.bmp(320, 180)
                val e = AppEntry(pkg, ri.loadLabel(pm).toString(), ri.loadIcon(pm).bmp(176, 176), banner, launch)
                cache[pkg] = e
                out.add(e)
            }
        }
        return out.sortedBy { it.label.lowercase() }
    }

    fun invalidate() = cache.clear()

    /** Pinned apps first (in saved order), then the rest. Hidden apps removed. */
    fun ordered(all: List<AppEntry>, prefs: Prefs): List<AppEntry> {
        val hidden = prefs.hidden
        val byPkg = all.associateBy { it.pkg }
        val pinned = prefs.pinned.mapNotNull { byPkg[it] }.filter { it.pkg !in hidden }
        val rest = all.filter { it.pkg !in hidden && it.pkg !in prefs.pinned }
        return pinned + rest
    }
}
