package online.ghostnode.tvlauncher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Other apps inside Multiview panes, as Android "freeform" windows that Ghost TV places
 * exactly over a pane (needs the TV's developer settings enable_freeform_support=1, read at
 * boot, and enable_non_resizable_multi_window=1). Each app is shrunk as a whole picture, not
 * re-laid out for the small window: it's marked fixed-size (Android's FORCE_NON_RESIZE_APP
 * compat switch, so force_resizable_activities must be 0) and started at full-screen size,
 * so when the window is made pane-sized Android scales it down (size-compat mode). Multiview sits on top, see-through where an
 * app pane is, so the app shows through; going into the pane brings the app's window to
 * the front, so it gets the remote's keys. All through the shell (Shizuku): `am start
 * --windowingMode 5` (freeform), `am task resize`, and `am stack remove` when Multiview
 * ends (the app's window closes; the app itself isn't stopped).
 */
object AppWindows {
    private const val TAG = "GhostAppWin"
    private const val FREEFORM = 5
    /** Tasks Ghost TV opened in panes: package -> task id. */
    private val tasks = java.util.concurrent.ConcurrentHashMap<String, Int>()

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

    /** Starts [comp] full-size as a window and waits for the package's task to settle. */
    private fun open(ctx: Context, pkg: String, comp: ComponentName): T? {
        if (!startFull(ctx, comp)) ShizukuShell.exec("am start --windowingMode $FREEFORM -n ${comp.flattenToShortString()}")
        var t: T? = null
        for (i in 0 until 20) { Thread.sleep(150); t = tasksOf(pkg).firstOrNull(); if (t != null) break }
        // A splash screen may hand over to the real screen in a new task: look again.
        Thread.sleep(1500)
        return tasksOf(pkg).firstOrNull() ?: t
    }

    /**
     * Opens [pkg] as a window over [rect] (screen px: l, t, r, b), or moves its window
     * there. Returns the task id, or null if it couldn't ([lastError] says why).
     * Many apps open through a splash screen that starts the real screen in a new task
     * (YouTube, SmartTube): that task doesn't get the full-screen start size (or isn't a
     * window at all), so it's closed and the real screen is started directly instead.
     * Moving a task into a window by hand (nesting tasks) leaves the TV's window manager
     * broken, so that is never done; an app that still won't open in a window is closed
     * and reported.
     */
    fun place(ctx: Context, pkg: String, rect: IntArray): Int? {
        val g = gen
        lastError = null
        if (pkg in refused) { lastError = NO_WINDOW; return null }
        return synchronized(this) {
            when {
                g != gen || !MultiViewActivity.running -> null
                pkg in refused -> { lastError = NO_WINDOW; null }
                else -> placeNow(ctx, pkg, rect, g)
            }
        }
    }

    private const val NO_WINDOW = "This app won't open in a window"
    /** Apps that wouldn't open in a window: not tried again (each try flashes them full screen). */
    private val refused = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
    /** Bumped when Multiview ends: placements still queued or running then stop. */
    @Volatile private var gen = 0

    private fun placeNow(ctx: Context, pkg: String, rect: IntArray, g: Int): Int? {
        val comp = component(ctx, pkg) ?: return null
        var t = tasksOf(pkg).firstOrNull()
        if (t == null || !t.freeform) {
            // Not open, or open full screen: (re)open it as a window. A full-screen task of
            // the app is closed first (its window can't change mode from here).
            for (o in tasksOf(pkg)) ShizukuShell.exec("am stack remove ${o.id}")
            fixedSize(pkg)
            t = open(ctx, pkg, comp)
            val top = t?.top
            if (t != null && top != null && top != comp && (!t.freeform || !isFull(t.bounds))) {
                Log.i(TAG, "$pkg handed over to ${top.flattenToShortString()} in task ${t.id}: starting that directly")
                for (o in tasksOf(pkg)) ShizukuShell.exec("am stack remove ${o.id}")
                t = if (startFull(ctx, top)) { Thread.sleep(1500); tasksOf(pkg).firstOrNull() } else open(ctx, pkg, comp)
            }
        }
        if (g != gen) { Log.i(TAG, "Multiview ended while opening $pkg"); for (o in tasksOf(pkg)) ShizukuShell.exec("am stack remove ${o.id}"); return null }
        val id = t?.id ?: run { Log.w(TAG, "no task for $pkg"); lastError = "It didn't open"; return null }
        if (!t.freeform) {
            Log.w(TAG, "$pkg opened full screen: closing it")
            refused += pkg
            Thread.sleep(500)  // its splash may still be handing over
            for (o in tasksOf(pkg)) ShizukuShell.exec("am stack remove ${o.id}")
            lastError = NO_WINDOW
            return null
        }
        ShizukuShell.exec("am task resize $id ${rect[0]} ${rect[1]} ${rect[2]} ${rect[3]}")
        tasks[pkg] = id
        Log.i(TAG, "$pkg task $id at ${rect.joinToString()}")
        return id
    }

    private fun isFull(b: IntArray) = b[0] <= 0 && b[1] <= 0 && b[2] - b[0] >= 1900 && b[3] - b[1] >= 1060

    private val fixed = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    /** Marks [pkg] fixed-size, so a smaller window scales it down instead of re-laying it out. */
    private fun fixedSize(pkg: String) {
        if (!fixed.add(pkg)) return
        ShizukuShell.exec("settings put global force_resizable_activities 0; settings put global enable_non_resizable_multi_window 1; am compat enable FORCE_NON_RESIZE_APP $pkg")
    }

    /**
     * Starts [comp] as a window the size of the whole screen: the size the app lays itself
     * out for, which Android then keeps and scales from. `am start` can't give a size, so
     * Ghost TV starts it itself, with the launch bounds and the window mode in the options.
     */
    /** Test hook (AgentBadge winstart): [mode] 0 = options key only, 1 = setter only, 2 = both. */
    fun testStart(ctx: Context, comp: String, mode: Int) {
        val cn = ComponentName.unflattenFromString(comp) ?: return
        Log.i(TAG, "test start $comp mode $mode: ${startFull(ctx, cn, mode)}")
        Thread.sleep(2500)
        for (t in tasksOf(cn.packageName)) Log.i(TAG, "test task ${t.id} ${t.top?.flattenToShortString()} bounds ${t.bounds.joinToString()} freeform=${t.freeform}")
    }

    private fun startFull(ctx: Context, comp: ComponentName, mode: Int = 2): Boolean = runCatching {
        val m = ctx.resources.displayMetrics
        val dm = (ctx.getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager)
            .getDisplay(android.view.Display.DEFAULT_DISPLAY)
        val size = android.graphics.Point().also { @Suppress("DEPRECATION") dm.getRealSize(it) }
        val o = android.app.ActivityOptions.makeBasic()
            .setLaunchBounds(android.graphics.Rect(0, 0, size.x.takeIf { it > 0 } ?: m.widthPixels, size.y.takeIf { it > 0 } ?: m.heightPixels))
        if (mode >= 1) runCatching {
            android.app.ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType).invoke(o, FREEFORM)
        }.onFailure { Log.w(TAG, "setLaunchWindowingMode: $it") }
        val b = o.toBundle()
        if (mode != 1) b.putInt("android.activity.windowingMode", FREEFORM)
        Log.i(TAG, "start ${comp.flattenToShortString()} options ${b.keySet().joinToString { k -> "$k=${b.get(k)}" }}")
        ctx.startActivity(Intent(Intent.ACTION_MAIN).setComponent(comp).addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), b)
        true
    }.onFailure { Log.w(TAG, "start ${comp.flattenToShortString()}", it) }.getOrDefault(false)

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
