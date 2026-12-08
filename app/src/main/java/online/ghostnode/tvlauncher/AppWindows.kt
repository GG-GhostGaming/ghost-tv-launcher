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
 * fixed-size (Android's FORCE_NON_RESIZE_APP compat switch), opened as a window at full-screen
 * size BEHIND Multiview ([openBehind]: Multiview keeps the keys, the pane says "Opening…"),
 * then shrunk onto the pane, so Android scales it evenly (size-compat). An app that won't
 * open behind goes the old way under [LaunchCover]: opened full screen, made a window of the
 * pane's shape by [WinTool] (Android's window-organizer API, run as the shell user) and
 * restarted in place.
 * Never by nesting tasks (`am stack move-task`): that breaks the TV's window manager.
 * `am stack remove` closes the window when Multiview ends (the app itself isn't stopped).
 */
object AppWindows {
    private const val TAG = "GhostAppWin"
    private const val FREEFORM = 5
    /** The TV's screen in px (Android's logical size here). */
    private const val SCREEN_W = 1920
    /** Tasks Ghost TV opened in panes: package -> task id. */
    private val tasks = java.util.concurrent.ConcurrentHashMap<String, Int>()
    /** Being put in a pane right now (its window isn't another app's to take in). */
    private val placing = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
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

    /** Why the last [place] of each app failed, for its pane to show. */
    private val errors = java.util.concurrent.ConcurrentHashMap<String, String>()
    fun errorFor(pkg: String): String? = errors[pkg]
    /** Each app's placing goes one at a time; different apps' side by side (see [covered]). */
    private val locks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    private const val NO_WINDOW = "This app won't open in a window"
    /** Apps that wouldn't open in a window: not tried again (each try flashes them full screen). */
    private val refused = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
    /** Bumped when Multiview ends: placements still queued or running then stop. */
    @Volatile private var gen = 0

    /**
     * Opens [pkg] as a window over [rect] (screen px: l, t, r, b), or moves its window
     * there. Returns the task id, or null if it couldn't ([errorFor] says why).
     * Several apps open side by side (each mostly waits for its app to start, behind
     * Multiview); the old full-screen ways go one at a time. Dropped if Multiview ends meanwhile.
     */
    fun place(ctx: Context, pkg: String, rect: IntArray): Int? {
        // Not before what was open in TV mode is gone (beginSession).
        runCatching { ready.await(10, java.util.concurrent.TimeUnit.SECONDS) }
        val g = gen
        errors.remove(pkg)
        placing += pkg
        return try {
            synchronized(locks.getOrPut(pkg) { Any() }) {
                when {
                    g != gen || !MultiViewActivity.running -> null
                    pkg in refused -> { errors[pkg] = NO_WINDOW; null }
                    else -> placeNow(ctx, pkg, rect, g)
                }
            }
        } finally { placing -= pkg }.also { if (it != null) watch(ctx) }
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
        // Already a window right on this pane (left from before Ghost TV restarted or updated):
        // keep it. Closing it would stop the app and mean a cold start (~10 s).
        // (Only if it's scaled down into it, i.e. laid out big: one that started after it was
        // shrunk laid itself out at the pane's size.)
        if (have != null && have.freeform && tasks[pkg] == null && have.bounds.contentEquals(rect) && fixedNow(pkg) == true &&
            (scaleOf(pkg) ?: 1f) < 0.99f) {
            tasks[pkg] = have.id; placed[pkg] = rect; shapes[pkg] = rect; laidOutAt[pkg] = sizes[pkg] ?: 0
            Log.i(TAG, "$pkg: kept its window already on the pane (task ${have.id})")
            return have.id
        }
        if (have != null && have.freeform && tasks[pkg] == have.id) {
            // Already a window: the same shape just moves/scales; another shape lays it out again.
            if (sameShape(shapes[pkg], rect) && laidOutAt[pkg] == sizes[pkg]) {
                // (Android may keep a window taller than asked, its minimum: compare with what we asked.)
                if (!placed[pkg].contentEquals(rect)) resize(pkg, have.id, rect)
                return have.id
            }
            return covered(ctx) { reshape(ctx, pkg, have.id, rect); have.id }
        }
        // Fixed-size first (that restarts the app, so any full-screen task of it goes too), then
        // opened behind Multiview at the size it's laid out at, just off the right edge (Android
        // keeps a strip of it on screen, behind Multiview), and shrunk into the pane: Android
        // scales it evenly. No full-screen moment, no restart, and you keep using Multiview.
        fixedSize(pkg)
        for (o in tasksOf(pkg)) ShizukuShell.exec("am stack remove ${o.id}")
        val big = bigFor(pkg, rect)
        val behind = openBehind(ctx, pkg, launch, intArrayOf(SCREEN_W, 0, SCREEN_W + big[2], big[3]), g)
        if (g != gen) { Log.i(TAG, "Multiview ended while opening $pkg"); for (o in tasksOf(pkg)) ShizukuShell.exec("am stack remove ${o.id}"); return null }
        if (behind != null && behind.freeform) {
            laidOutAt[pkg] = sizes[pkg] ?: 0; shapes[pkg] = rect
            // (One resize to a slightly different size first: Android skips a resize to the same bounds.)
            ShizukuShell.exec("am task resize ${behind.id} ${rect[0]} ${rect[1]} ${rect[2] - 2} ${rect[3] - 2}")
            resize(pkg, behind.id, rect)
            // Its first frames at the new size (apps often draw a blank one, then content).
            Thread.sleep(600)
            Log.i(TAG, "$pkg opened behind Multiview, laid out at ${big[2]}x${big[3]}, no restart")
            return behind.id
        }
        // It wouldn't (it came up full screen, e.g. its splash screen handed over to a new task):
        // the old way, under the cover: full screen, made a window, restarted in place.
        Log.i(TAG, "$pkg didn't open behind as a window (${behind?.let { "task ${it.id} full screen" } ?: "no task"}): the old way")
        return covered(ctx) {
            val started = behind != null || runCatching { ctx.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                .onFailure { Log.w(TAG, "start $pkg", it) }.isSuccess
            val t = if (started) settle(pkg) else null
            when {
                !started -> { errors[pkg] = "It didn't open"; null }
                g != gen -> { Log.i(TAG, "Multiview ended while opening $pkg"); for (o in tasksOf(pkg)) ShizukuShell.exec("am stack remove ${o.id}"); null }
                t == null -> { Log.w(TAG, "no task for $pkg"); errors[pkg] = "It didn't open"; null }
                !reshape(ctx, pkg, t.id, rect) -> {
                    Log.w(TAG, "$pkg didn't become a window: closing it")
                    refused += pkg
                    for (o in tasksOf(pkg)) ShizukuShell.exec("am stack remove ${o.id}")
                    errors[pkg] = NO_WINDOW
                    null
                }
                else -> {
                    // The app opened full screen over Multiview (which stopped): bring Multiview
                    // back on top, unless you're using an app pane.
                    if (!MultiViewActivity.inAppPane) MultiViewActivity.open(ctx, quiet = true)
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
        if (have != null && have.freeform && tasks[pkg] == null && have.bounds.contentEquals(rect) && fixedNow(pkg) == false) {
            tasks[pkg] = have.id; placed[pkg] = rect; shapes[pkg] = rect; laidOutAt[pkg] = 100
            Log.i(TAG, "$pkg: kept its window already on the pane (task ${have.id})")
            return have.id
        }
        // (A window from when it was set smaller is scaled: that one is opened again.)
        if (have != null && have.freeform && tasks[pkg] == have.id && (laidOutAt[pkg] ?: 100) >= 100) {
            if (!placed[pkg].contentEquals(rect)) resize(pkg, have.id, rect)
            return have.id
        }
        // Was it a TV app's fixed-size switch before (a test install)? Off again.
        // (Only if it's on: resetting stops the app, a cold start.)
        if ((fixed.remove(pkg) || unfixed.add(pkg)) && fixedNow(pkg) != false) ShizukuShell.exec("am compat reset FORCE_NON_RESIZE_APP $pkg")
        for (o in tasksOf(pkg)) ShizukuShell.exec("am stack remove ${o.id}")
        // Opened behind Multiview, right where the pane is.
        val t = openBehind(ctx, pkg, launch, rect, g)
        return when {
            g != gen -> { for (o in tasksOf(pkg)) ShizukuShell.exec("am stack remove ${o.id}"); null }
            t == null -> { errors[pkg] = "It didn't open"; null }
            else -> {
                // A splash screen's hand-over task may have come up full screen: make it a window.
                if (!t.freeform) {
                    val out = winTool(ctx, "win ${t.id} ${rect[0]} ${rect[1]} ${rect[2]} ${rect[3]}")
                    if (!out.startsWith("OK")) Log.w(TAG, "WinTool win for $pkg: $out")
                }
                shapes[pkg] = rect; laidOutAt[pkg] = 100
                ShizukuShell.exec("am task resize ${t.id} ${rect[0]} ${rect[1]} ${rect[2] - 2} ${rect[3] - 2}")
                resize(pkg, t.id, rect)
                Log.i(TAG, "$pkg is a phone/tablet app: opened as a window${if (t.freeform) " behind Multiview" else " (came up full screen first)"}, no restart")
                if (!t.freeform && !MultiViewActivity.inAppPane) MultiViewActivity.open(ctx, quiet = true)
                t.id
            }
        }
    }

    /**
     * Starts [pkg] as a window at [bounds] BEHIND Multiview, which keeps the keys and covers it
     * (its pane shows "Opening…") until it's ready. Android creates an activity started that way
     * but doesn't run it until it next works out what's visible: bringing Multiview (or the app
     * pane you're in) forward again does that. Returns the app's newest task once one of its own
     * windows has drawn (it must have, at its full size, before it is shrunk into the pane: shrunk before it starts, it lays itself out at the pane's size), or after 60 s whatever it has (maybe a full-screen task: its splash
     * screen handed over to one); null if it didn't start.
     */
    private fun openBehind(ctx: Context, pkg: String, launch: Intent, bounds: IntArray, g: Int): T? {
        val opts = android.app.ActivityOptions.makeBasic()
            .setLaunchBounds(android.graphics.Rect(bounds[0], bounds[1], bounds[2], bounds[3])).toBundle().apply {
                // Both hidden from apps (ActivityOptions.setLaunchWindowingMode / setAvoidMoveToFront); their keys work.
                putInt("android.activity.windowingMode", FREEFORM)
                putBoolean("android.activity.avoidMoveToFront", true)
            }
        val before = windowsOf(pkg).map { it.first }.toSet()
        val started = runCatching { ctx.startActivity(Intent(launch).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), opts) }
            .onFailure { Log.w(TAG, "start $pkg", it) }.isSuccess
        if (!started) return null
        val t0 = android.os.SystemClock.uptimeMillis()
        var kicks = 0; var ok = 0
        while (g == gen) {
            val el = android.os.SystemClock.uptimeMillis() - t0
            if (el > 60_000) break
            if ((kicks == 0 && el > 300) || (kicks == 1 && el > 3000) || (kicks == 2 && el > 7000)) { kicks++; kick(ctx) }
            val ws = windowsOf(pkg)
            val ready = ws.none { it.second } && ws.any { it.first !in before && it.third == "HAS_DRAWN" }
            if (ready) { if (++ok >= 2) break } else ok = 0
            // (Not too often: a window dump is heavy for this TV, and the app is busy starting.)
            Thread.sleep(250)
        }
        val t = tasksOf(pkg).firstOrNull()
        Log.i(TAG, "$pkg started behind in ${android.os.SystemClock.uptimeMillis() - t0} ms (${if (ok >= 2) "drawn" else "not drawn yet"}, " +
            "$kicks nudges): ${t?.let { "task ${it.id}${if (it.freeform) " window" else " FULL SCREEN"} at ${it.bounds.joinToString()}" } ?: "no task"}")
        return t
    }

    /** The old full-screen ways (loading cover up, app shown full screen, restarted): one app at a time. */
    private fun <R> covered(ctx: Context, block: () -> R): R = synchronized(this) { LaunchCover.during(ctx, block) }

    /** Has Android work out what's visible again ([openBehind]), leaving you where you are. */
    private fun kick(ctx: Context) {
        // Opened from Home, Home's screen is still there under Multiview, and the app was created
        // under it: hidden, so never started. Home goes to the bottom, under the apps.
        val out = winTool(ctx, "homeback")
        if (!out.startsWith("OK")) Log.w(TAG, "WinTool homeback: $out")
        val here = active
        // (In a pane, its app or player keeps the keys: only nudged by bringing it forward again.)
        if (MultiViewActivity.inAppPane) { if (here != null) focus(ctx, here) } else MultiViewActivity.open(ctx, quiet = true)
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
        val big = bigFor(pkg, pane)
        laidOutAt[pkg] = sizes[pkg] ?: 0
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

    /**
     * The window [pkg] is laid out in for [pane] (0, 0, w, h): TV apps (and phone apps at Auto)
     * the pane's shape filling the screen; phone apps made smaller the pane's size divided by
     * the size (70% = laid out 1/0.7 as big), at most filling the screen.
     */
    private fun bigFor(pkg: String, pane: IntArray): IntArray {
        val w = pane[2] - pane[0]; val h = pane[3] - pane[1]
        val fill = if (w * 1080L > h * 1920L) intArrayOf(0, 0, SCREEN_W, (1920L * h / w).toInt())
            else intArrayOf(0, 0, (1080L * w / h).toInt(), 1080)
        val pct = sizes[pkg] ?: 0
        return if (pct in 1..99) {
            val bw = (w * 100L / pct).toInt(); val bh = (h * 100L / pct).toInt()
            if (bw <= fill[2] && bh <= fill[3]) intArrayOf(0, 0, bw, bh) else fill
        } else fill
    }

    /** How much [pkg]'s main window is scaled down (size-compat), from `dumpsys window`; null if not found. */
    private fun scaleOf(pkg: String): Float? = runCatching {
        val out = ShizukuShell.exec("dumpsys window windows | grep -E 'Window #|mGlobalScale='").out
        var mine = false
        for (line in out.lineSequence()) {
            windowRe.find(line)?.let { mine = it.groupValues[2].startsWith("$pkg/"); return@let }
            if (mine) Regex("mGlobalScale=([0-9.]+)").find(line)?.let { return@runCatching it.groupValues[1].toFloat() }
        }
        null
    }.getOrNull()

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
        ShizukuShell.exec("settings put global force_resizable_activities 0; settings put global enable_non_resizable_multi_window 1")
        // Android keeps the switch; setting it again stops the app (a cold start, ~10 s): only if it's off.
        if (fixedNow(pkg) != true) ShizukuShell.exec("am compat enable FORCE_NON_RESIZE_APP $pkg")
    }

    /** Whether [pkg] has the fixed-size switch on now (null if that couldn't be read). */
    private fun fixedNow(pkg: String): Boolean? = runCatching {
        val line = ShizukuShell.exec("dumpsys platform_compat | grep 'ChangeId(181136395'").out
        if ("packageOverrides" !in line) null else "$pkg=true" in line
    }.getOrNull()

    /** Where [pkg]'s pane window was last put (screen px), or null. */
    fun paneOf(pkg: String): IntArray? = placed[pkg]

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

    fun closeAll() { gen++; active = null; homeRect = null; playerPane = null; fixTries.clear(); for (p in tasks.keys.toList()) close(p) }

    // ---- Multiview is a mode of its own ----------------------------------------------------
    // TV mode is the default and Multiview a mode: nothing crosses over. Starting it closes
    // every app window left from TV mode (Ghost TV's own player included); ending it closes
    // every window opened in it. What you see is what's running (system parts aside).

    /** Opened once [beginSession]'s clean-up is done: panes open only after it. */
    @Volatile private var ready = java.util.concurrent.CountDownLatch(0)
    /** Never closed: the system's own. Home, recents and the like aren't standard tasks anyway. */
    private val KEEP = setOf("android", "com.android.systemui")

    /** Multiview starts ([keep]: its own task). */
    fun beginSession(ctx: Context, keep: Int) {
        Prefs(ctx).mvActive = true
        val l = java.util.concurrent.CountDownLatch(1); ready = l
        Thread { try { sweep(ctx, keep, "TV mode") } catch (e: Exception) { Log.w(TAG, "begin", e) } finally { l.countDown() } }.start()
    }

    /** Multiview ended (Home came back): everything it opened goes. Also after Ghost TV restarted mid-session. */
    fun endSession(ctx: Context) {
        val prefs = Prefs(ctx)
        if (!prefs.mvActive) return
        prefs.mvActive = false
        Thread { runCatching { closeAll(); sweep(ctx, -1, "Multiview") }.onFailure { Log.w(TAG, "end", it) } }.start()
    }

    /** Closes every app task but [keep] and the system's. */
    private fun sweep(ctx: Context, keep: Int, from: String) {
        val gone = mutableListOf<String>()
        for (t in allTasks()) {
            if (!t.standard || t.id == keep || t.pkg in KEEP) continue
            ShizukuShell.exec("am stack remove ${t.id}")
            gone += "${t.pkg}#${t.id}"
        }
        seen.clear(); adopted.clear()
        Log.i(TAG, "closed what was left from $from: $gone")
    }

    /** The Home pane you're in (px), or null: windows something there opens go into it. */
    @Volatile var homeRect: IntArray? = null

    // ---- Windows opened from inside a pane go into that pane -------------------------------

    /** The app pane you're in (its package), or null: new windows opened then go into it. */
    @Volatile var active: String? = null
    private const val HOME = "#home"
    /** Tasks taken into a pane that aren't its app's own: pane package -> task ids. */
    private val adopted = java.util.concurrent.ConcurrentHashMap<String, MutableList<Int>>()
    /** Tasks that were there before (not ours to move). */
    private val seen = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<Int, Boolean>())
    @Volatile private var watching = false

    private data class AnyTask(val id: Int, val pkg: String, val freeform: Boolean, val standard: Boolean, val visible: Boolean, val bounds: IntArray)

    private fun allTasks(): List<AnyTask> {
        val out = ShizukuShell.exec("am stack list").out
        val res = mutableListOf<AnyTask>()
        var freeform = false; var standard = false
        val taskRe = Regex("""taskId=(\d+): \S+ bounds=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\].*visible=(\w+).*topActivity=ComponentInfo\{([^/}]+)/""")
        for (line in out.lineSequence()) {
            if (line.startsWith("RootTask")) { freeform = false; standard = false }
            if (line.trimStart().startsWith("configuration")) {
                freeform = "mWindowingMode=freeform" in line
                standard = "mActivityType=standard" in line
            }
            val m = taskRe.find(line) ?: continue
            val g = m.groupValues
            res += AnyTask(g[1].toInt(), g[7], freeform, standard, g[6] == "true", intArrayOf(g[2].toInt(), g[3].toInt(), g[4].toInt(), g[5].toInt()))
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
                while (g == gen && MultiViewActivity.running && (tasks.isNotEmpty() || homeRect != null || playerPane != null)) {
                    // Every 0.6 s, or right away when a window comes up ([poke]).
                    wake.tryAcquire(600, java.util.concurrent.TimeUnit.MILLISECONDS); wake.drainPermits()
                    runCatching { synchronized(this) { if (g == gen) { val all = allTasks(); adoptNew(ctx, all); keepInPanes(ctx, all) } } }.onFailure { Log.w(TAG, "watch", it) }
                }
            } finally { watching = false }
        }.start()
    }

    private val wake = java.util.concurrent.Semaphore(0)

    /** A window just came up somewhere (the accessibility service saw it): look now, not in 0.6 s. */
    fun poke() { if (watching) wake.release() }

    // ---- Nothing out of its pane -------------------------------------------------------------
    // A window can grow out of its pane by itself: an app switching to a landscape player,
    // a window asking for a size of its own, a pane that changed with the layout. Every look
    // (0.6 s) each pane's windows are checked against the pane and put back if they're out,
    // over another pane. A window Android won't make that small is left after a few tries.

    /** The Multiview Home pane's player: its task and pane (px), while it plays. */
    @Volatile var playerPane: Pair<Int, IntArray>? = null
    /** Tries per task and pane ("id@l,t,r,b"). */
    private val fixTries = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private fun keepInPanes(ctx: Context, all: List<AnyTask>) {
        val want = HashMap<Int, IntArray>()
        for ((p, id) in tasks) { if (p in placing) continue; placed[p]?.let { want[id] = it } }
        for ((owner, ids) in adopted) {
            val r = (if (owner == HOME) homeRect else placed[owner]) ?: continue
            for (id in ids) want[id] = r
        }
        playerPane?.let { (id, r) -> want[id] = r }
        for (t in all) {
            val r = want[t.id] ?: continue
            if (!t.visible) continue
            val b = t.bounds; val slack = 3
            val inside = t.freeform && b[0] >= r[0] - slack && b[1] >= r[1] - slack && b[2] <= r[2] + slack && b[3] <= r[3] + slack
            val key = "${t.id}@${r.joinToString(",")}"
            if (inside) { fixTries.remove(key); continue }
            val n = (fixTries[key] ?: 0) + 1; fixTries[key] = n
            if (n > 3) { if (n == 4) Log.w(TAG, "${t.pkg} task ${t.id} won't stay in its pane: ${b.joinToString()} (pane ${r.joinToString()})"); continue }
            Log.i(TAG, "${t.pkg} task ${t.id} out of its pane: ${b.joinToString()}${if (t.freeform) "" else " (full screen)"}, back to ${r.joinToString()}")
            if (!t.freeform) winTool(ctx, "win ${t.id} ${r[0]} ${r[1]} ${r[2]} ${r[3]}")
            ShizukuShell.exec("am task resize ${t.id} ${r[0]} ${r[1]} ${r[2] - 2} ${r[3] - 2}")
            ShizukuShell.exec("am task resize ${t.id} ${r[0]} ${r[1]} ${r[2]} ${r[3]}")
        }
    }

    private fun adoptNew(ctx: Context, all: List<AnyTask>) {
        val mine = tasks.values.toSet() + adopted.values.flatten() + listOfNotNull(playerPane?.first)
        for (t in all) {
            if (t.id in seen || t.id in mine || t.freeform || !t.standard || !t.visible || t.pkg == ctx.packageName) continue
            if (t.pkg in placing) continue
            val owner = if (t.pkg in tasks.keys) t.pkg else active ?: homeRect?.let { HOME }
            val pane = owner?.let { if (it == HOME) homeRect else placed[it] }
            if (owner == null || pane == null) { seen += t.id; continue }   // not from a pane: leave it
            val out = winTool(ctx, "win ${t.id} ${pane[0]} ${pane[1]} ${pane[2]} ${pane[3]}")
            if (!out.startsWith("OK")) { Log.w(TAG, "adopt ${t.pkg} task ${t.id}: $out"); seen += t.id; continue }
            ShizukuShell.exec("am task resize ${t.id} ${pane[0]} ${pane[1]} ${pane[2] - 2} ${pane[3] - 2}")
            ShizukuShell.exec("am task resize ${t.id} ${pane[0]} ${pane[1]} ${pane[2]} ${pane[3]}")
            if (t.pkg == owner) tasks[owner] = t.id else adopted.getOrPut(owner) { mutableListOf() } += t.id
            Log.i(TAG, "${t.pkg} opened task ${t.id}: put in the $owner pane")
            if (owner == HOME) {
                // Something the Home pane opened (not its own app launching, which places the app
                // itself): that pane's app now, on top there with the keys, closed with Multiview.
                tasks[t.pkg] = t.id; placed[t.pkg] = pane; adopted[HOME]?.remove(t.id)
                MultiViewActivity.homeApp.value = t.pkg
                MultiViewActivity.inAppPane = true; active = t.pkg
                runCatching { ctx.getSystemService(android.app.ActivityManager::class.java).moveTaskToFront(t.id, 0) }
                continue
            }
            // In that pane: it keeps the keys. Otherwise Multiview comes back on top.
            if (!MultiViewActivity.inAppPane) MultiViewActivity.open(ctx, quiet = true)
        }
    }
}
