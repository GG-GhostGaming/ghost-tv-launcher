package online.ghostnode.tvlauncher

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * Tiles for the Ghost TV quick settings panel. Written from scratch; the layout
 * and set of tiles follow Google TV's panel. The TV's own settings pages are
 * opened by their public intent actions (found with dumpsys on the G10).
 *
 * Tile ids: fixed ids below, plus "app:<package>", "ha:<entity_id>" and
 * "qs:<component>" for quick settings tiles that installed apps offer (the
 * same list a phone shows under "Add tiles").
 */
object QuickTiles {
    private const val TAG = "GhostPanel"
    private const val TVS = "com.android.tv.settings"

    class Def(val id: String, val label: String, val icon: ImageVector, val hint: String)

    val all = listOf(
        Def("inputs", "Inputs", Icons.Rounded.Input, "HDMI and other sources"),
        Def("multiview", "Multiview", Icons.Rounded.SpaceDashboard, "HDMI and Ghost TV panels side by side"),
        Def("picture", "Display", Icons.Rounded.Monitor, "Picture mode, brightness, colour"),
        Def("sound", "Sound", Icons.Rounded.Speaker, "Sound mode, speakers, eARC"),
        Def("network", "Wi-Fi", Icons.Rounded.Wifi, "Wi-Fi and Ethernet"),
        Def("bluetooth", "Bluetooth", Icons.Rounded.Bluetooth, "Bluetooth devices"),
        Def("sleep", "Sleep timer", Icons.Rounded.Bedtime, "Turn the TV off later"),
        Def("screensaver", "Screensaver", Icons.Rounded.Slideshow, "Start it now"),
        Def("energy", "Energy saving", Icons.Rounded.Eco, "Power and eco modes"),
        Def("accessibility", "Accessibility", Icons.Rounded.Accessibility, "Captions, text, audio description"),
        Def("cec", "HDMI-CEC", Icons.Rounded.SettingsInputHdmi, "Control other devices"),
        Def("gemini", "Gemini", Icons.Rounded.AutoAwesome, "Assistant"),
        Def("smarthome", "Smart home", Icons.Rounded.Home, "Ghost TV smart home tab"),
        Def("recents", "Recent apps", Icons.Rounded.ViewCarousel, "Switch apps, close running ones"),
        Def("power", "Turn off", Icons.Rounded.PowerSettingsNew, "Standby"),
        Def("restart", "Restart", Icons.Rounded.RestartAlt, "Press twice to restart the TV"),
        Def("settings", "Settings", Icons.Rounded.Settings, "All Android TV settings"),
        Def("ghost", "Ghost TV", Icons.Rounded.Tune, "Launcher settings"),
        Def("mark", "Report a problem", Icons.Rounded.BugReport, "Marks this moment in the diagnostics log"),
    )
    private val byId = all.associateBy { it.id }

    /** Google TV's order (Screensaver, Inputs, Display, Sound, Wi-Fi, Google Home,
     *  Bluetooth, Accessibility), then Ghost TV extras. */
    val defaults = listOf("screensaver", "inputs", "multiview", "picture", "sound", "network", "smarthome",
        "bluetooth", "accessibility", "sleep", "power")

    fun def(id: String): Def? = byId[id]

    // ---- Tiles from installed apps (android.service.quicksettings.TileService) ----

    class AppTile(val component: String, val label: String, val icon: android.graphics.drawable.Drawable?)

    fun appTiles(ctx: Context): List<AppTile> = try {
        val pm = ctx.packageManager
        pm.queryIntentServices(Intent("android.service.quicksettings.action.QS_TILE"), 0)
            .filter { it.serviceInfo.packageName != ctx.packageName }
            .map { r ->
                val si = r.serviceInfo
                AppTile(ComponentName(si.packageName, si.name).flattenToShortString(),
                    r.loadLabel(pm).toString().ifBlank { si.packageName }, runCatching { r.loadIcon(pm) }.getOrNull())
            }
            .sortedBy { it.label.lowercase() }
    } catch (t: Throwable) { Log.w(TAG, "tile services", t); emptyList() }

    /**
     * Presses an app's tile. The TV's SystemUI hosts tiles even without a
     * visible panel; `cmd statusbar` (shell user, via Shizuku) adds the tile to
     * SystemUI's list if needed and clicks it, so the app's TileService runs
     * exactly as it would from a phone's panel.
     */
    private fun clickAppTile(component: String) =
        shell("cmd statusbar add-tile $component >/dev/null 2>&1; cmd statusbar click-tile $component")

    // ---- Sleep timer ---------------------------------------------------------

    val sleepSteps = listOf(0, 15, 30, 60, 90, 120)

    /** Minutes left on the sleep timer, 0 when off. */
    fun sleepLeft(prefs: Prefs): Int {
        val at = prefs.sleepAt
        if (at == 0L) return 0
        val left = at - SystemClock.elapsedRealtime()
        return if (left <= 0) 0 else ((left + 59_999) / 60_000).toInt()
    }

    /** Next step after the current one: off → 15 → 30 → 60 → 90 → 120 → off. */
    fun cycleSleep(ctx: Context, prefs: Prefs): Int {
        val cur = sleepLeft(prefs)
        val next = sleepSteps.firstOrNull { it > cur } ?: 0
        setSleep(ctx, prefs, next)
        return next
    }

    fun setSleep(ctx: Context, prefs: Prefs, minutes: Int) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(ctx, 7, Intent(ctx, SleepReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        am.cancel(pi)
        if (minutes <= 0) { prefs.sleepAt = 0; return }
        val at = SystemClock.elapsedRealtime() + minutes * 60_000L
        prefs.sleepAt = at
        try { am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi) }
        catch (_: SecurityException) { am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi) }
    }

    // ---- Status lines ------------------------------------------------------

    /** "Wi-Fi · MyNetwork", "Ethernet", "Offline". Blocking (may ask the shell for the SSID). */
    fun networkStatus(ctx: Context): String {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "Offline"
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> {
                val ssid = try {
                    if (ShizukuShell.hasPermission())
                        Regex("connected to \"([^\"]+)\"").find(ShizukuShell.exec("cmd wifi status").out)?.groupValues?.get(1)
                    else null
                } catch (_: Throwable) { null }
                if (ssid != null) "Wi-Fi · $ssid" else "Wi-Fi"
            }
            else -> "Connected"
        }
    }

    fun bluetoothOn(ctx: Context): Boolean =
        Settings.Global.getInt(ctx.contentResolver, Settings.Global.BLUETOOTH_ON, 0) != 0

    // ---- Actions -----------------------------------------------------------

    private fun start(ctx: Context, i: Intent): Boolean = try {
        ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (t: Throwable) { Log.w(TAG, "start failed: $i", t); false }

    private fun tvs(ctx: Context, action: String, cls: String? = null): Boolean {
        val i = Intent(action)
        if (cls != null) i.component = ComponentName(TVS, cls)
        return start(ctx, i) || (cls != null && start(ctx, Intent(action))) || start(ctx, Intent(Settings.ACTION_SETTINGS))
    }

    private fun shell(cmd: String) = Thread {
        try { if (ShizukuShell.hasPermission()) ShizukuShell.exec(cmd) } catch (t: Throwable) { Log.w(TAG, cmd, t) }
    }.apply { isDaemon = true }.start()

    /**
     * Runs a tile. Returns true when the panel should close (something opened
     * on top), false when the tile changed state in place.
     */
    fun run(ctx: Context, prefs: Prefs, id: String): Boolean {
        when {
            id.startsWith("app:") -> { Remaps.perform(ctx, id); return true }
            id.startsWith("qs:") -> { clickAppTile(id.removePrefix("qs:")); return false }
            id.startsWith("ha:") -> {
                val ha = HomeAssistant(prefs)
                val eid = id.removePrefix("ha:")
                Thread {
                    try {
                        val e = ha.states(withAreas = false)?.firstOrNull { it.id == eid }
                            ?: HomeAssistant.Entity(eid, eid, "", eid.substringBefore('.'))
                        ha.press(e)
                    } catch (t: Throwable) { Log.w(TAG, id, t) }
                }.start()
                return false
            }
        }
        when (id) {
            "inputs" -> SystemActions.openInputs(ctx)
            "picture" -> tvs(ctx, Settings.ACTION_DISPLAY_SETTINGS, "com.tcl.settings.PictureActivity")
            "sound" -> tvs(ctx, "com.android.tv.action.VIEW_SOUND_SETTINGS", "com.tcl.settings.SoundActivity")
            "network" -> tvs(ctx, Settings.ACTION_WIFI_SETTINGS)
            "bluetooth" -> tvs(ctx, "com.android.tv.settings.ACCESSORIES_CONNECTED_DEVICES", "com.tcl.settings.accessories.AccessoriesActivity")
            "energy" -> tvs(ctx, "com.android.tv.settings.action.ENERGY_SAVING", "com.tcl.settings.energysaver.EnergySavingActivity")
            "accessibility" -> tvs(ctx, Settings.ACTION_ACCESSIBILITY_SETTINGS)
            "cec" -> tvs(ctx, "com.android.tv.settings.CEC", "com.tcl.settings.channel.InputControlActivity")
            "screensaver" -> SystemActions.startScreensaverNow()
            "gemini" -> SystemActions.openGemini(ctx)
            "smarthome" -> Remaps.perform(ctx, "ghost:SmartHome")
            "recents" -> AppSwitcherActivity.open(ctx)
            "multiview" -> MultiViewActivity.open(ctx)
            "ghost" -> start(ctx, Intent(ctx, MainActivity::class.java).putExtra("tab", "Settings")
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            "power" -> PowerAnim.sleepThen(ctx) { shell("input keyevent KEYCODE_SLEEP") }
            "restart" -> shell("svc power reboot")
            "settings" -> SystemActions.openSettings(ctx)
            "sleep" -> { cycleSleep(ctx, prefs); return false }
            "mark" -> { GhostLog.mark("Report a problem tile"); android.widget.Toast.makeText(ctx, "Marked in the diagnostics log", android.widget.Toast.LENGTH_SHORT).show(); return false }
            else -> return false
        }
        return true
    }
}

/** Sleep timer fired: put the TV in standby. */
class SleepReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Prefs(ctx).sleepAt = 0
        val done = goAsync()
        Thread {
            try {
                // A cold process gets the Shizuku binder a moment after start.
                repeat(20) { if (ShizukuShell.hasPermission()) return@repeat; Thread.sleep(250) }
                if (ShizukuShell.hasPermission()) {
                    val gate = java.util.concurrent.CountDownLatch(1)
                    PowerAnim.sleepThen(ctx) { ShizukuShell.exec("input keyevent KEYCODE_SLEEP"); gate.countDown() }
                    gate.await(5, java.util.concurrent.TimeUnit.SECONDS)
                } else Log.w("GhostPanel", "sleep timer: Shizuku not available")
            } catch (t: Throwable) { Log.w("GhostPanel", "sleep timer", t) }
            done.finish()
        }.start()
    }
}
