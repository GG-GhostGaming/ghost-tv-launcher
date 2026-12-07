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

    /** The package's task: (id, freeform?) from the window manager's dump, or null. */
    private fun find(pkg: String): Pair<Int, Boolean>? {
        val out = ShizukuShell.exec("dumpsys activity activities | grep -E '[*] Task\\{[^ ]+ #[0-9]+ type=standard A=[0-9]+:$pkg[ :]' | head -1").out
        val m = Regex("#(\\d+) .*mode=(\\w+)").find(out) ?: return null
        return m.groupValues[1].toInt() to (m.groupValues[2] == "freeform")
    }

    /** Why the last [place] failed, for the pane to show. */
    @Volatile var lastError: String? = null

    /**
     * Opens [pkg] as a window over [rect] (screen px: l, t, r, b), or moves its window
     * there. Returns the task id, or null if it couldn't ([lastError] says why).
     * Apps that open through a splash screen which starts the real screen in a new task
     * (SmartTube) end up full screen: Android gives that task no window, and moving it into
     * one by hand (nesting tasks) leaves the TV's window manager in a broken state, so
     * those are closed again and reported instead.
     */
    fun place(ctx: Context, pkg: String, rect: IntArray): Int? {
        lastError = null
        val comp = component(ctx, pkg) ?: return null
        var t = find(pkg)
        if (t == null || !t.second) {
            // Not open, or open full screen: (re)open it as a window. A full-screen task of
            // the app is closed first (its window can't change mode from here).
            if (t != null) ShizukuShell.exec("am stack remove ${t.first}")
            fixedSize(pkg)
            if (!startFull(ctx, comp)) ShizukuShell.exec("am start --windowingMode $FREEFORM -n ${comp.flattenToShortString()}")
            for (i in 0 until 20) { Thread.sleep(150); t = find(pkg); if (t != null) break }
            // A splash screen may hand over to the real screen in a new task: look again.
            Thread.sleep(1500); t = find(pkg) ?: t
        }
        val id = t?.first ?: run { Log.w(TAG, "no task for $pkg"); lastError = "It didn't open"; return null }
        if (!t.second) {
            Log.w(TAG, "$pkg opened full screen (splash screen into a new task): closing it")
            ShizukuShell.exec("am stack remove $id")
            lastError = "This app won't open in a window (it starts through its own splash screen)"
            return null
        }
        ShizukuShell.exec("am task resize $id ${rect[0]} ${rect[1]} ${rect[2]} ${rect[3]}")
        tasks[pkg] = id
        Log.i(TAG, "$pkg task $id at ${rect.joinToString()}")
        return id
    }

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
    private fun startFull(ctx: Context, comp: ComponentName): Boolean = runCatching {
        val m = ctx.resources.displayMetrics
        val dm = (ctx.getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager)
            .getDisplay(android.view.Display.DEFAULT_DISPLAY)
        val size = android.graphics.Point().also { @Suppress("DEPRECATION") dm.getRealSize(it) }
        val b = android.app.ActivityOptions.makeBasic()
            .setLaunchBounds(android.graphics.Rect(0, 0, size.x.takeIf { it > 0 } ?: m.widthPixels, size.y.takeIf { it > 0 } ?: m.heightPixels))
            .toBundle()
        b.putInt("android.activity.windowingMode", FREEFORM)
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

    fun closeAll() { for (p in tasks.keys.toList()) close(p) }
}
