package online.ghostnode.tvlauncher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log
import kotlin.concurrent.thread

/**
 * Everything that talks to the system or to the stock Google TV launcher.
 * Intents found by reading launcherx's manifest (see docs/STATUS.md). Anything
 * needing privileges goes through Shizuku (shell uid).
 */
object SystemActions {
    private const val TAG = "GhostSys"
    const val GTV = "com.google.android.apps.tv.launcherx"
    const val SELF = "online.ghostnode.tvlauncher"
    private const val A11Y = "$SELF/$SELF.HomeKeyService"

    private fun shell(cmd: String, done: ((ShizukuShell.Result?) -> Unit)? = null) {
        thread(isDaemon = true) {
            val r = try { if (ShizukuShell.hasPermission()) ShizukuShell.exec(cmd) else null }
                    catch (t: Throwable) { Log.w(TAG, cmd, t); null }
            done?.invoke(r)
        }
    }

    private fun start(ctx: Context, i: Intent): Boolean = try {
        ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (t: Throwable) { Log.w(TAG, "start failed: $i", t); false }

    private fun resolves(ctx: Context, i: Intent) = ctx.packageManager.resolveActivity(i, 0) != null

    /** Ghost TV's own quick settings panel. */
    fun openQuickPanel(ctx: Context) = QuickPanelActivity.open(ctx)

    /** Google TV's quick-settings side panel (needs STATUS_BAR_SERVICE, so via shell).
     *  Falls back to Android TV settings when Google TV is disabled. */
    fun openGooglePanel(ctx: Context) {
        val panel = Intent("android.app.action.OPEN_NOTIFICATION_HANDLER_PANEL")
        if (ShizukuShell.hasPermission() && resolves(ctx, panel)) shell("am start -a android.app.action.OPEN_NOTIFICATION_HANDLER_PANEL")
        else openSettings(ctx)
    }

    /** Input picker: same as pressing the remote's input key. */
    fun openInputs(ctx: Context) {
        if (ShizukuShell.hasPermission()) shell("input keyevent KEYCODE_TV_INPUT")
        else openSettings(ctx)
    }

    fun openSettings(ctx: Context) = start(ctx, Intent(Settings.ACTION_SETTINGS))

    fun openProfiles(ctx: Context) {
        val i = Intent().setComponent(ComponentName(GTV, "$GTV.profile.chooser.ProfileChooserActivity"))
        if (!resolves(ctx, i) || !start(ctx, i)) start(ctx, Intent(Settings.ACTION_SETTINGS))
    }

    /** Gemini / Assistant. The launcherx GEMINI_CHAT intent shows nothing when
     *  called from outside, so use the system assist path the remote button uses. */
    fun openGemini(ctx: Context) {
        if (ShizukuShell.hasPermission()) shell("input keyevent KEYCODE_ASSIST")
        else start(ctx, Intent(Intent.ACTION_ASSIST))
    }

    /** Typed question for Gemini: the same GLOBAL_SEARCH path Google TV's search box uses. */
    fun askGemini(ctx: Context, query: String) {
        val q = query.trim()
        if (q.isEmpty()) { openGemini(ctx); return }
        val tries = listOf(
            Intent("android.search.action.GLOBAL_SEARCH").putExtra(android.app.SearchManager.QUERY, q),
            Intent(Intent.ACTION_WEB_SEARCH).putExtra(android.app.SearchManager.QUERY, q),
            Intent(Intent.ACTION_SEARCH).putExtra(android.app.SearchManager.QUERY, q),
        )
        if (tries.none { resolves(ctx, it) && start(ctx, it) }) openGemini(ctx)
    }

    fun openPlayStore(ctx: Context) {
        val i = ctx.packageManager.getLeanbackLaunchIntentForPackage("com.android.vending")
            ?: ctx.packageManager.getLaunchIntentForPackage("com.android.vending")
        if (i != null) start(ctx, i)
    }

    fun openGoogleTv(ctx: Context): Boolean {
        if (isGoogleHomeDisabled(ctx)) return false
        // Let the user stay in Google TV for a while without being bounced back.
        HomeKeyService.allowGoogleHomeUntil = android.os.SystemClock.uptimeMillis() + 10 * 60_000L
        return start(ctx, Intent().setComponent(ComponentName(GTV, "$GTV.home.HomeActivity")))
    }

    // ---- Home-button setup -------------------------------------------------

    const val SETUP = "com.google.android.tungsten.setupwraith"

    /** Direct Home: Google TV and Google's setup app disabled for user 0, so TCL's
     *  startDockOrHome lands on Ghost TV. */
    fun isGoogleHomeDisabled(ctx: Context): Boolean = try {
        ctx.packageManager.getApplicationEnabledSetting(GTV) == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
    } catch (_: Exception) { false }

    /** Ghost TV is Home: Google TV disabled, or kept running behind Ghost TV for Google Home. */
    fun isGhostHome(ctx: Context): Boolean = isGoogleHomeDisabled(ctx) || Prefs(ctx).keepGoogleTv

    /**
     * Google Home integration: Google TV's app stays enabled (its core services answer
     * Google Home's "what's playing" and remote requests), Ghost TV stays the Home app:
     * the key service takes the Home button and sends you back whenever Google TV's
     * home screen comes up (e.g. right after boot). Google's setup app stays disabled.
     */
    fun setGoogleHomeLink(ctx: Context, on: Boolean, done: (Boolean) -> Unit) {
        Prefs(ctx).keepGoogleTv = on
        shell(
            (if (on) "pm enable $GTV; " else "pm disable-user --user 0 $GTV; ") +
            "cmd package set-home-activity --user 0 $SELF/.MainActivity; " +
            "cur=\$(settings get secure enabled_accessibility_services); " +
            "case \"\$cur\" in *HomeKeyService*) ;; null|'') settings put secure enabled_accessibility_services $A11Y ;; " +
            "*) settings put secure enabled_accessibility_services \"\$cur:$A11Y\" ;; esac; " +
            "settings put secure accessibility_enabled 1"
        ) { done(it?.code == 0) }
    }

    fun isHomeKeyServiceOn(ctx: Context): Boolean {
        val s = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        return s.split(':').any { it.equals(A11Y, true) || it.equals("$SELF/.HomeKeyService", true) }
    }

    /** Make Ghost TV the Home app and catch the Home key. Reversible with [releaseHome].
     *  TCL always starts the highest-priority Home (Google TV = 2, Google setup = 1,
     *  us = 0), so both are disabled for user 0 (not uninstalled). */
    fun takeHome(done: (Boolean) -> Unit) = shell(
        "pm disable-user --user 0 $GTV; pm disable-user --user 0 $SETUP; " +
        "cmd package set-home-activity --user 0 $SELF/.MainActivity; " +
        "cur=\$(settings get secure enabled_accessibility_services); " +
        "case \"\$cur\" in *HomeKeyService*) ;; null|'') settings put secure enabled_accessibility_services $A11Y ;; " +
        "*) settings put secure enabled_accessibility_services \"\$cur:$A11Y\" ;; esac; " +
        "settings put secure accessibility_enabled 1"
    ) { done(it?.code == 0) }

    /**
     * Ghost TV is the Home app (Google TV disabled) but its key service has gone from
     * the accessibility list: another app (Shizuku+'s automation bridge) rewrote
     * the list without it. Put it back, keeping whatever else is there.
     */
    fun ensureKeyService(ctx: Context) {
        if (isHomeKeyServiceOn(ctx)) return
        val gtvOff = runCatching { ctx.packageManager.getApplicationEnabledSetting(GTV) }.getOrNull() in
            setOf(android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER, android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED)
        if (!gtvOff && !Prefs(ctx).keepGoogleTv) return
        android.util.Log.w("GhostKeys", "key service missing from the accessibility list, adding it back")
        shell(
            "cur=\$(settings get secure enabled_accessibility_services); " +
            "case \"\$cur\" in *HomeKeyService*) ;; null|'') settings put secure enabled_accessibility_services $A11Y ;; " +
            "*) settings put secure enabled_accessibility_services \"\$cur:$A11Y\" ;; esac; " +
            "settings put secure accessibility_enabled 1"
        )
    }

    /** The service is enabled in settings but not bound (happens after some updates): toggle it. */
    fun rebindKeyService() = shell(
        "cur=\$(settings get secure enabled_accessibility_services); " +
        "rest=\$(echo \"\$cur\" | tr ':' '\n' | grep -v HomeKeyService | paste -sd: -); " +
        "settings put secure enabled_accessibility_services \"\${rest:-null}\"; sleep 1; " +
        "settings put secure enabled_accessibility_services \"\${rest:+\$rest:}$A11Y\"; settings put secure accessibility_enabled 1"
    )

    fun releaseHome(done: (Boolean) -> Unit) = shell(
        "pm enable $SETUP; pm enable $GTV; " +
        "cmd package set-home-activity --user 0 $GTV/.home.HomeActivity; " +
        "cur=\$(settings get secure enabled_accessibility_services); " +
        "new=\$(echo \"\$cur\" | tr ':' '\\n' | grep -v HomeKeyService | paste -sd: -); " +
        "settings put secure enabled_accessibility_services \"\${new:-null}\""
    ) { done(it?.code == 0) }

    // ---- Privacy toggles ---------------------------------------------------

    data class Tracker(val pkg: String, val name: String, val what: String)

    val trackers = listOf(
        Tracker("tv.samba.ssm.ui", "Samba TV", "Content recognition: identifies what's on screen and reports it"),
        Tracker("com.tcl.logkit", "TCL LogKit", "Uploads system and remote-input logs"),
        Tracker("com.tcl.interactive", "TCL Interactive", "Interactive ads / overlays"),
        Tracker("com.tcl.channelplus", "TCL Channel+", "Sponsored channels"),
        Tracker("com.tcl.messagebox", "TCL Message Box", "Push promos over XMPP, full-screen pop-ups"),
        Tracker("com.tcl.dashboard", "TCL Dashboard", "TCL promo dashboard"),
        Tracker("com.android.adservices.api", "Android Ad Services", "Ad-targeting topics / attribution"),
        Tracker("com.google.android.feedback", "Google Feedback", "Crash and feedback upload"),
    )

    /** Returns map pkg -> enabled (null if not installed). Blocking: call off the UI thread. */
    fun trackerStates(ctx: Context): Map<String, Boolean?> = trackers.associate { t ->
        t.pkg to try {
            val st = ctx.packageManager.getApplicationEnabledSetting(t.pkg)
            st == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT ||
                st == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } catch (_: IllegalArgumentException) { null }
    }

    fun setPackageEnabled(pkg: String, enabled: Boolean, done: (Boolean) -> Unit) =
        shell(if (enabled) "pm enable $pkg" else "pm disable-user --user 0 $pkg") { done(it?.code == 0) }

    // ---- Screensaver -------------------------------------------------------

    fun setOurScreensaver(done: (Boolean) -> Unit) = shell(
        "settings put secure screensaver_components $SELF/.VideoDream; settings put secure screensaver_enabled 1; " +
        "pm grant $SELF android.permission.READ_MEDIA_VIDEO 2>/dev/null; " +
        "pm grant $SELF android.permission.READ_EXTERNAL_STORAGE 2>/dev/null; true"
    ) { done(it?.code == 0) }

    fun restoreGoogleScreensaver(done: (Boolean) -> Unit) = shell(
        "settings put secure screensaver_components com.google.android.apps.tv.dreamx/.service.Backdrop"
    ) { done(it?.code == 0) }

    /**
     * Screensaver and sleep, set from Ghost TV (the TV's own timers otherwise start the
     * screensaver at 10 min and sleep at ~19). The TV's values are kept for "Use the TV's settings".
     * sleep_timeout is the total time without input before sleep (-1 = never).
     */
    fun applyPower(prefs: Prefs) {
        if (!prefs.powerManaged || !ShizukuShell.hasPermission()) return
        if (prefs.powerOriginal.isBlank()) {
            val r = ShizukuShell.exec("settings get system screen_off_timeout; settings get secure sleep_timeout; settings get secure screensaver_enabled").out
            prefs.powerOriginal = r.trim().lines().joinToString("|") { it.trim() }
            Log.i("GhostPower", "TV's own values: ${prefs.powerOriginal}")
        }
        val saver = prefs.saverAfterMin * 60_000L
        var sleep = prefs.sleepAfterMin * 60_000L
        if (sleep in 1..saver) sleep = saver + 60_000L
        val screenOff = when { saver > 0 -> saver; sleep > 0 -> sleep; else -> Int.MAX_VALUE.toLong() }
        ShizukuShell.exec("settings put secure screensaver_enabled ${if (saver > 0) 1 else 0}; " +
            "settings put system screen_off_timeout $screenOff; settings put secure sleep_timeout ${if (sleep > 0) sleep else -1}")
        Log.i("GhostPower", "screensaver ${prefs.saverAfterMin} min, sleep ${prefs.sleepAfterMin} min")
    }

    /** Back to the TV's own screensaver and sleep times. */
    fun restorePower(prefs: Prefs) {
        val o = prefs.powerOriginal.split("|")
        prefs.powerManaged = false
        if (o.size < 3 || !ShizukuShell.hasPermission()) return
        ShizukuShell.exec("settings put system screen_off_timeout ${o[0]}; settings put secure sleep_timeout ${o[1]}; settings put secure screensaver_enabled ${o[2]}")
        prefs.powerOriginal = ""
    }

    fun startScreensaverNow() = shell("am start -n com.android.systemui/.Somnambulator || cmd dreams start-dreaming 2>/dev/null")
}
