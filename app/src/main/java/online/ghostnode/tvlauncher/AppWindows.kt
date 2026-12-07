package online.ghostnode.tvlauncher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Other apps inside Multiview panes, as Android "freeform" windows that Ghost TV places
 * exactly over a pane (needs the TV's developer setting enable_freeform_support=1, read at
 * boot, plus enable_non_resizable_multi_window=1 and force_resizable_activities=0, set here).
 * Multiview sits on top, see-through where an app pane is, so the app shows through; going
 * into the pane brings the app's window to the front, so it gets the remote's keys.
 *
 * Each app is shrunk as a whole picture, not re-laid out for the small window: it's marked
 * fixed-size (Android's FORCE_NON_RESIZE_APP compat switch), opened normally full screen
 * (so it lays itself out for the whole screen, splash screens that hand over to a new task
 * included), and then its task is turned into a window over the pane by [WinTool] (Android's
 * window-organizer API, run as the shell user), so Android scales it down (size-compat).
 * Never by nesting tasks (`am stack move-task`): that breaks the TV's window manager.
 * `am stack remove` closes the window when Multiview ends (the app itself isn't stopped).
 */
object AppWindows {
    private const val TAG = "GhostAppWin"
    private const val FREEFORM = 5
    /** Tasks Ghost TV opened in panes: package -> task id. */
    private val tasks = java.util.concurrent.ConcurrentHashMap<String, Int>()
    /** Where each was last put. */
    private val placed = java.util.concurrent.ConcurrentHashMap<String, IntArray>()

    /** Freeform windows are on (TV settings); otherwise apps can't go in panes. */
    fun supported(): Boolean = runCatching {
        ShizukuShell.exec("settings get global enable_freeform_support").out.trim() == "1"
    }.getOrDefault(false)

    fun component(ctx: Context, pkg: String): ComponentName? {
        val pm = ctx.packageManager
        return (pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg))?.component
    }

    /** One of the package's tasks, from `am stack list`. */
    private data class T(val id: Int, val top: ComponentName?, val bounds: IntArray, val freeform: Boolean)

    /** The package's tasks, newest first. */
    private fun tasksOf(pkg: String): List<T> {
        val out = ShizukuShell.exec("am stack list").out
        val res = mutableListOf<T>()
        var freeform = false
        val taskRe = Regex("""taskId=(\d+): \S+ bounds=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\].*topActivity=ComponentInfo\{([^}]+)\}""")
        for (line in out.lineSequence()) {
            if (line.startsWith("RootTask")) freeform = false
            if ("mWindowingMode=" in line && line.trimStart().startsWith("configuration")) freeform = "mWindowingMode=freeform" in line
            val m = taskRe.find(line) ?: continue
            val top = ComponentName.unflattenFromString(m.groupValues[6])
            if (top?.packageName != pkg) continue
            res += T(m.groupValues[1].toInt(), top, IntArray(4) { m.groupValues[2 + it].toInt() }, freeform)
        }
        return res.sortedByDescending { it.id }
    }

    /** The package's task: (id, freeform?), or null. */
    private fun find(pkg: String): Pair<Int, Boolean>? = tasksOf(pkg).firstOrNull()?.let { it.id to it.freeform }

    /** Why the last [place] failed, for the pane to show. */
    @Volatile var lastError: String? = null

    private const val NO_WINDOW = "This app won't open in a window"
    /** Apps that wouldn't open in a window: not tried again (each try flashes them full screen). */
    private val refused = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
    /** Bumped when Multiview ends: placements still queued or running then stop. */
    @Volatile private var gen = 0

    /**
     * Opens [pkg] as a window over [rect] (screen px: l, t, r, b), or moves its window
     * there. Returns the task id, or null if it couldn't ([lastError] says why).
     * One at a time; dropped if Multiview ends meanwhile.
     */
    fun place(ctx: Context, pkg: String, rect: IntArray): Int? {
        val g = gen
        lastError = null
        return synchronized(this) {
            when {
                g != gen || !MultiViewActivity.running -> null
                pkg in refused -> { lastError = NO_WINDOW; null }
                else -> placeNow(ctx, pkg, rect, g)
            }
        }
    }

    private fun placeNow(ctx: Context, pkg: String, pane: IntArray, g: Int): Int? {
        // Apps lay out for the whole 16:9 screen and are scaled as one picture, so the window
        // is the biggest 16:9 area centred in the pane (no black band on one side).
        val rect = fit16x9(pane)
        val pm = ctx.packageManager
        val launch = pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg) ?: return null
        val have = tasksOf(pkg).firstOrNull()
        if (have != null && have.freeform) {
            // (Android may keep a window taller than asked, its minimum: compare with what we asked.)
            if (tasks[pkg] != have.id || !placed[pkg].contentEquals(rect)) resize(pkg, have.id, rect)
            return have.id
        }
        // Fixed-size first (that restarts the app, so any full-screen task of it goes too),
        // then open it normally, full screen.
        fixedSize(pkg)
        for (o in tasksOf(pkg)) ShizukuShell.exec("am stack remove ${o.id}")
        runCatching { ctx.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { Log.w(TAG, "start $pkg", it); lastError = "It didn't open"; return null }
        val t = settle(pkg)
        if (g != gen) { Log.i(TAG, "Multiview ended while opening $pkg"); for (o in tasksOf(pkg)) ShizukuShell.exec("am stack remove ${o.id}"); return null }
        if (t == null) { Log.w(TAG, "no task for $pkg"); lastError = "It didn't open"; return null }
        val out = winTool(ctx, "win ${t.id} ${rect[0]} ${rect[1]} ${rect[2]} ${rect[3]}")
        if (!out.startsWith("OK")) Log.w(TAG, "WinTool for $pkg: $out")
        val now = tasksOf(pkg).firstOrNull { it.id == t.id }
        if (now == null || !now.freeform) {
            Log.w(TAG, "$pkg didn't become a window: closing it")
            refused += pkg
            for (o in tasksOf(pkg)) ShizukuShell.exec("am stack remove ${o.id}")
            lastError = NO_WINDOW
            return null
        }
        // The window-organizer move leaves the picture where it was; a resize puts it right
        // (one to a slightly different size first: Android skips a resize to the same bounds).
        ShizukuShell.exec("am task resize ${t.id} ${rect[0]} ${rect[1]} ${rect[2] - 2} ${rect[3] - 2}")
        val id = resize(pkg, t.id, rect)
        // The app opened full screen over Multiview (which stopped): bring Multiview back on
        // top, unless you're using an app pane.
        if (!MultiViewActivity.inAppPane) MultiViewActivity.open(ctx)
        return id
    }

    private fun fit16x9(r: IntArray): IntArray {
        val w = r[2] - r[0]; val h = r[3] - r[1]
        return if (w * 9 > h * 16) {
            val fw = h * 16 / 9; val l = r[0] + (w - fw) / 2
            intArrayOf(l, r[1], l + fw, r[3])
        } else {
            val fh = w * 9 / 16; val t = r[1] + (h - fh) / 2
            intArrayOf(r[0], t, r[2], t + fh)
        }
    }

    private fun resize(pkg: String, id: Int, rect: IntArray): Int {
        ShizukuShell.exec("am task resize $id ${rect[0]} ${rect[1]} ${rect[2]} ${rect[3]}")
        tasks[pkg] = id; placed[pkg] = rect
        Log.i(TAG, "$pkg task $id at ${rect.joinToString()}")
        return id
    }

    /**
     * Waits for [pkg]'s task to appear and then to stay the same for a second (a splash
     * screen may hand over to the real screen in a new task). Newest task, or null.
     */
    private fun settle(pkg: String): T? {
        var last: Int? = null
        var same = 0
        for (i in 0 until 24) {
            Thread.sleep(250)
            val id = tasksOf(pkg).firstOrNull()?.id
            if (id != null && id == last) { if (++same >= 4) break } else same = 0
            last = id
        }
        return tasksOf(pkg).firstOrNull()
    }

    /** Runs [WinTool] as the shell user (app_process with this APK). */
    private fun winTool(ctx: Context, args: String): String =
        ShizukuShell.exec("CLASSPATH=${ctx.applicationInfo.sourceDir} app_process /system/bin ${WinTool::class.java.name} $args 2>&1").out.trim()

    private val fixed = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    /** Marks [pkg] fixed-size, so a smaller window scales it down instead of re-laying it out. */
    private fun fixedSize(pkg: String) {
        if (!fixed.add(pkg)) return
        ShizukuShell.exec("settings put global force_resizable_activities 0; settings put global enable_non_resizable_multi_window 1; am compat enable FORCE_NON_RESIZE_APP $pkg")
    }

    /** Still open? */
    fun alive(pkg: String): Boolean = find(pkg) != null

    /** Brings the app's window to the front (it takes the keys). */
    fun focus(ctx: Context, pkg: String) {
        val id = tasks[pkg] ?: find(pkg)?.first ?: return
        runCatching { ctx.getSystemService(android.app.ActivityManager::class.java).moveTaskToFront(id, 0) }
            .onFailure { Log.w(TAG, "front $id", it) }
    }

    /** Closes the pane window of [pkg] (Multiview changed that pane, or ended). */
    fun close(pkg: String) {
        val id = tasks.remove(pkg) ?: return
        ShizukuShell.exec("am stack remove $id")
        Log.i(TAG, "closed $pkg task $id")
    }

    fun closeAll() { gen++; for (p in tasks.keys.toList()) close(p) }
}
