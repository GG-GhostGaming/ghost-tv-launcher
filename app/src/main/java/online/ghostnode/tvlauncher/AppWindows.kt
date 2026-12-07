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
 * Each app fills its pane as a whole picture, not re-laid out for a tiny window: it's marked
 * fixed-size (Android's FORCE_NON_RESIZE_APP compat switch) and opened normally full screen
 * (splash screens that hand over to a new task included); [WinTool] (Android's
 * window-organizer API, run as the shell user) turns its task into a window of the pane's
 * shape at full-screen size and restarts it in place, and the window is then shrunk onto the
 * pane, so Android scales it evenly (size-compat). [LaunchCover] hides all of that.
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
        }.also { if (it != null) watch(ctx) }
    }

    private fun placeNow(ctx: Context, pkg: String, rect: IntArray, g: Int): Int? {
        val pm = ctx.packageManager
        val launch = pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg) ?: return null
        val have = tasksOf(pkg).firstOrNull()
        val tv = Apps.isTv(ctx, pkg)
        // A phone/tablet app at its own size resizes like any window. Made smaller, it goes the
        // TV apps' way: laid out in a bigger window, then scaled down into the pane.
        val pct = if (tv) 100 else Prefs(ctx).mvSize(pkg)
        if (!tv && pct >= 100) return placePhone(ctx, pkg, launch, rect, g, have)
        sizes[pkg] = if (tv) 0 else pct
        if (have != null && have.freeform && tasks[pkg] == have.id) {
            // Already a window: the same shape just moves/scales; another shape lays it out again.
            if (sameShape(shapes[pkg], rect) && laidOutAt[pkg] == sizes[pkg]) {
                // (Android may keep a window taller than asked, its minimum: compare with what we asked.)
                if (!placed[pkg].contentEquals(rect)) resize(pkg, have.id, rect)
                return have.id
            }
            return LaunchCover.during(ctx) { reshape(ctx, pkg, have.id, rect); have.id }
        }
        return LaunchCover.during(ctx) {
            // Fixed-size first (that restarts the app, so any full-screen task of it goes too),
            // then open it normally, full screen.
            fixedSize(pkg)
            for (o in tasksOf(pkg)) ShizukuShell.exec("am stack remove ${o.id}")
            val started = runCatching { ctx.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                .onFailure { Log.w(TAG, "start $pkg", it) }.isSuccess
            val t = if (started) settle(pkg) else null
            when {
                !started -> { lastError = "It didn't open"; null }
                g != gen -> { Log.i(TAG, "Multiview ended while opening $pkg"); for (o in tasksOf(pkg)) ShizukuShell.exec("am stack remove ${o.id}"); null }
                t == null -> { Log.w(TAG, "no task for $pkg"); lastError = "It didn't open"; null }
                !reshape(ctx, pkg, t.id, rect) -> {
                    Log.w(TAG, "$pkg didn't become a window: closing it")
                    refused += pkg
                    for (o in tasksOf(pkg)) ShizukuShell.exec("am stack remove ${o.id}")
                    lastError = NO_WINDOW
                    null
                }
                else -> {
                    // The app opened full screen over Multiview (which stopped): bring Multiview
                    // back on top, unless you're using an app pane.
                    if (!MultiViewActivity.inAppPane) MultiViewActivity.open(ctx)
                    t.id
                }
            }
        }
    }

    /**
     * A phone or tablet app: those resize like any window, so it opens straight into the pane
     * as a window of the pane's size and lays itself out for it. No fixed-size switch, no
     * restart, and no full-screen moment (which stopped the other panes' apps for a second).
     */
    private fun placePhone(ctx: Context, pkg: String, launch: Intent, rect: IntArray, g: Int, have: T?): Int? {
        // (A window from when it was set smaller is scaled: that one is opened again.)
        if (have != null && have.freeform && tasks[pkg] == have.id && (laidOutAt[pkg] ?: 100) !in 1..99) {
            if (!placed[pkg].contentEquals(rect)) resize(pkg, have.id, rect)
            return have.id
        }
        return LaunchCover.during(ctx) {
            // Was it a TV app's fixed-size switch before (a test install)? Off again.
            if (fixed.remove(pkg) || unfixed.add(pkg)) ShizukuShell.exec("am compat reset FORCE_NON_RESIZE_APP $pkg")
            for (o in tasksOf(pkg)) ShizukuShell.exec("am stack remove ${o.id}")
            val opts = android.app.ActivityOptions.makeBasic()
                .setLaunchBounds(android.graphics.Rect(rect[0], rect[1], rect[2], rect[3])).toBundle()
                // ActivityOptions.setLaunchWindowingMode is hidden from apps; its bundle key works.
                .apply { putInt("android.activity.windowingMode", FREEFORM) }
            val started = runCatching { ctx.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), opts) }
                .onFailure { Log.w(TAG, "start $pkg", it) }.isSuccess
            val t = if (started) settle(pkg) else null
            when {
                !started -> { lastError = "It didn't open"; null }
                g != gen -> { for (o in tasksOf(pkg)) ShizukuShell.exec("am stack remove ${o.id}"); null }
                t == null -> { lastError = "It didn't open"; null }
                else -> {
                    // A splash screen's hand-over task may have come up full screen: make it a window.
                    if (!t.freeform) {
                        val out = winTool(ctx, "win ${t.id} ${rect[0]} ${rect[1]} ${rect[2]} ${rect[3]}")
                        if (!out.startsWith("OK")) Log.w(TAG, "WinTool win for $pkg: $out")
                    }
                    shapes[pkg] = rect; laidOutAt[pkg] = 100
                    ShizukuShell.exec("am task resize ${t.id} ${rect[0]} ${rect[1]} ${rect[2] - 2} ${rect[3] - 2}")
                    resize(pkg, t.id, rect)
                    Log.i(TAG, "$pkg is a phone/tablet app: opened as a window, no restart")
                    if (!MultiViewActivity.inAppPane) MultiViewActivity.open(ctx)
                    t.id
                }
            }
        }
    }
    private val unfixed = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    /** Size each app is placed at (percent; 0 = a TV app, filling the screen first) and was laid out at. */
    private val sizes = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val laidOutAt = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** Pane each app was last laid out for (its shape). */
    private val shapes = java.util.concurrent.ConcurrentHashMap<String, IntArray>()
    private fun sameShape(a: IntArray?, b: IntArray): Boolean {
        if (a == null) return false
        val ra = (a[2] - a[0]).toFloat() / (a[3] - a[1]); val rb = (b[2] - b[0]).toFloat() / (b[3] - b[1])
        return kotlin.math.abs(ra / rb - 1f) < 0.03f
    }

    /**
     * Makes task [id] a window that fills [pane] exactly, whatever its shape: the app is laid
     * out at the pane's shape blown up to the whole screen's height (or width), restarted in
     * place so Android takes that as its size, then shrunk into the pane (size-compat scales
     * it evenly, so its video keeps its proportions). False if it won't become a window.
     */
    private fun reshape(ctx: Context, pkg: String, id: Int, pane: IntArray): Boolean {
        val w = pane[2] - pane[0]; val h = pane[3] - pane[1]
        val fill = if (w * 1080L > h * 1920L) intArrayOf(0, 0, 1920, (1920L * h / w).toInt())
            else intArrayOf(0, 0, (1080L * w / h).toInt(), 1080)
        // TV apps: the pane's shape filling the screen. Phone apps made smaller: the pane's size
        // divided by the size (70% = laid out 1/0.7 as big), at most filling the screen.
        val pct = sizes[pkg] ?: 0
        val big = if (pct in 1..99) {
            val bw = (w * 100L / pct).toInt(); val bh = (h * 100L / pct).toInt()
            if (bw <= fill[2] && bh <= fill[3]) intArrayOf(0, 0, bw, bh) else fill
        } else fill
        laidOutAt[pkg] = pct
        val out = winTool(ctx, "win $id ${big[0]} ${big[1]} ${big[2]} ${big[3]}")
        if (!out.startsWith("OK")) Log.w(TAG, "WinTool win for $pkg: $out")
        val now = tasksOf(pkg).firstOrNull { it.id == id }
        if (now == null || !now.freeform) return false
        val before = windowsOf(pkg).map { it.first }.toSet()
        val r = winTool(ctx, "restart $id")
        if (!r.startsWith("OK")) Log.w(TAG, "WinTool restart for $pkg: $r")
        // Wait until it's back: a new window of its own (not its splash) that has drawn. A fixed
        // wait uncovered slow apps (SmartTube) while they were still coming back: a flash.
        val t0 = android.os.SystemClock.uptimeMillis()
        Thread.sleep(500)
        var ok = 0
        while (android.os.SystemClock.uptimeMillis() - t0 < 8000) {
            val ws = windowsOf(pkg)
            val ready = ws.isNotEmpty() && ws.none { it.second } && ws.any { it.first !in before && it.third == "HAS_DRAWN" }
            if (ready) { if (++ok >= 2) break } else ok = 0
            Thread.sleep(150)
        }
        Log.i(TAG, "$pkg back after restart in ${android.os.SystemClock.uptimeMillis() - t0} ms (${if (ok >= 2) "drawn" else "timed out"})")
        shapes[pkg] = pane
        // The window-organizer move leaves the picture where it was; a resize puts it right
        // (one to a slightly different size first: Android skips a resize to the same bounds).
        ShizukuShell.exec("am task resize $id ${pane[0]} ${pane[1]} ${pane[2] - 2} ${pane[3] - 2}")
        resize(pkg, id, pane)
        // Its first frames at the new size (apps often draw a blank one, then content).
        Thread.sleep(600)
        return true
    }

    private val windowRe = Regex("Window\\{(\\w+) u\\d+ (.*)\\}")
    private val drawRe = Regex("mDrawState=(\\w+)")

    /** [pkg]'s windows from `dumpsys window`: (window id, is a splash screen, draw state). */
    private fun windowsOf(pkg: String): List<Triple<String, Boolean, String>> {
        val out = runCatching { ShizukuShell.exec("dumpsys window windows | grep -E 'Window #|mDrawState='").out }.getOrDefault("")
        val res = ArrayList<Triple<String, Boolean, String>>()
        var cur: Pair<String, Boolean>? = null
        for (line in out.lineSequence()) {
            val w = windowRe.find(line)
            if (w != null) {
                val name = w.groupValues[2]
                cur = if (name.startsWith("$pkg/") || name == "Splash Screen $pkg") w.groupValues[1] to name.startsWith("Splash") else null
                continue
            }
            val d = drawRe.find(line) ?: continue
            cur?.let { res += Triple(it.first, it.second, d.groupValues[1]) }; cur = null
        }
        return res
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
        // Its newest window (a player it opened may have closed since).
        val id = tasksOf(pkg).firstOrNull { it.freeform }?.id ?: tasks[pkg] ?: return
        runCatching { ctx.getSystemService(android.app.ActivityManager::class.java).moveTaskToFront(id, 0) }
            .onFailure { Log.w(TAG, "front $id", it) }
    }

    /** Closes the pane window of [pkg] (Multiview changed that pane, or ended), and any it took in. */
    fun close(pkg: String) {
        val id = tasks.remove(pkg) ?: return
        val ids = (listOf(id) + tasksOf(pkg).filter { it.freeform }.map { it.id } + (adopted.remove(pkg) ?: emptyList())).distinct()
        for (t in ids) ShizukuShell.exec("am stack remove $t")
        Log.i(TAG, "closed $pkg tasks $ids")
    }

    fun closeAll() { gen++; active = null; for (p in tasks.keys.toList()) close(p) }

    // ---- Windows opened from inside a pane go into that pane -------------------------------

    /** The app pane you're in (its package), or null: new windows opened then go into it. */
    @Volatile var active: String? = null
    /** Tasks taken into a pane that aren't its app's own: pane package -> task ids. */
    private val adopted = java.util.concurrent.ConcurrentHashMap<String, MutableList<Int>>()
    /** Tasks that were there before (not ours to move). */
    private val seen = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<Int, Boolean>())
    @Volatile private var watching = false

    private data class AnyTask(val id: Int, val pkg: String, val freeform: Boolean, val standard: Boolean, val visible: Boolean)

    private fun allTasks(): List<AnyTask> {
        val out = ShizukuShell.exec("am stack list").out
        val res = mutableListOf<AnyTask>()
        var freeform = false; var standard = false
        val taskRe = Regex("""taskId=(\d+): .*visible=(\w+).*topActivity=ComponentInfo\{([^/}]+)/""")
        for (line in out.lineSequence()) {
            if (line.startsWith("RootTask")) { freeform = false; standard = false }
            if (line.trimStart().startsWith("configuration")) {
                freeform = "mWindowingMode=freeform" in line
                standard = "mActivityType=standard" in line
            }
            val m = taskRe.find(line) ?: continue
            res += AnyTask(m.groupValues[1].toInt(), m.groupValues[3], freeform, standard, m.groupValues[2] == "true")
        }
        return res
    }

    /**
     * While Multiview has app panes: an app in a pane that opens a new window (SmartTube's
     * player, another app) would get the whole screen; it's put into the pane instead: the
     * pane of the app it belongs to, else the one you're in. Not restarted (that would stop
     * what it's playing): Android scales its full-screen picture into the pane.
     */
    fun watch(ctx: Context) {
        if (watching) return
        watching = true
        val g = gen
        seen.clear(); runCatching { allTasks().forEach { seen += it.id } }
        Thread {
            try {
                while (g == gen && MultiViewActivity.running && tasks.isNotEmpty()) {
                    Thread.sleep(600)
                    runCatching { synchronized(this) { if (g == gen) adoptNew(ctx) } }.onFailure { Log.w(TAG, "watch", it) }
                }
            } finally { watching = false }
        }.start()
    }

    private fun adoptNew(ctx: Context) {
        val mine = tasks.values.toSet() + adopted.values.flatten()
        for (t in allTasks()) {
            if (t.id in seen || t.id in mine || t.freeform || !t.standard || !t.visible || t.pkg == ctx.packageName) continue
            val owner = if (t.pkg in tasks.keys) t.pkg else active
            val pane = owner?.let { placed[it] }
            if (owner == null || pane == null) { seen += t.id; continue }   // not from a pane: leave it
            val out = winTool(ctx, "win ${t.id} ${pane[0]} ${pane[1]} ${pane[2]} ${pane[3]}")
            if (!out.startsWith("OK")) { Log.w(TAG, "adopt ${t.pkg} task ${t.id}: $out"); seen += t.id; continue }
            ShizukuShell.exec("am task resize ${t.id} ${pane[0]} ${pane[1]} ${pane[2] - 2} ${pane[3] - 2}")
            ShizukuShell.exec("am task resize ${t.id} ${pane[0]} ${pane[1]} ${pane[2]} ${pane[3]}")
            if (t.pkg == owner) tasks[owner] = t.id else adopted.getOrPut(owner) { mutableListOf() } += t.id
            Log.i(TAG, "${t.pkg} opened task ${t.id}: put in the $owner pane")
            // In that pane: it keeps the keys. Otherwise Multiview comes back on top.
            if (!MultiViewActivity.inAppPane) MultiViewActivity.open(ctx)
        }
    }
}
