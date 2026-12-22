package online.ghostnode.tvlauncher

import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import online.ghostnode.tvlauncher.ui.GhostTheme
import online.ghostnode.tvlauncher.ui.HomeRoot
import online.ghostnode.tvlauncher.ui.SettingsScreen
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import rikka.shizuku.Shizuku

class MainActivity : ComponentActivity() {
    private lateinit var prefs: Prefs
    private var refreshKey by mutableIntStateOf(0)
    private var showSettings by mutableStateOf(false)
    private var settingsPage by mutableStateOf<Pair<String, Long>?>(null)
    private var accent by mutableLongStateOf(0xFF8AB4F8)
    private var tabRequest by mutableStateOf<Pair<String, Long>?>(null)

    private val ui = Handler(Looper.getMainLooper())
    // While Home is on screen, check for updates every 20 minutes.
    private val updateLoop = object : Runnable {
        override fun run() { Updater.maybeCheck(this@MainActivity); ui.postDelayed(this, Updater.INTERVAL_MS) }
    }

    private val shizukuReady = Shizuku.OnBinderReceivedListener {
        runOnUiThread { ShizukuShell.requestPermissionIfNeeded() }
        // Diagnostics logger (keeps running across our restarts; restarted after a reboot).
        ui.postDelayed({ GhostLog.ensureRunning(this); SystemActions.ensureKeyService(this) }, 3000)
    }

    private companion object { var shown: java.lang.ref.WeakReference<MainActivity>? = null }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        online.ghostnode.tvlauncher.core.Events.start(this)
        Updater.watchOff(this)
        prefs = Prefs(this)
        accent = prefs.accent
        // Google TV enabled while our key service holds Home = the Google Home integration mode
        // (also when it was switched on over adb).
        // Follows the real state (Google TV can be switched over adb too).
        prefs.keepGoogleTv = !SystemActions.isGoogleHomeDisabled(this) && SystemActions.isHomeKeyServiceOn(this)
        Shizuku.addBinderReceivedListenerSticky(shizukuReady)
        ShizukuKeeper.watch(this)
        // A Google Home now-playing session left over from before an update/crash.
        CastDecoy.sweep()
        // Screensaver / sleep times are Ghost TV's (Settings › Screensaver).
        kotlin.concurrent.thread { SystemActions.applyPower(Prefs(this)) }
        // One Home only: another copy (opened some other way, unseen behind) goes.
        shown?.get()?.takeIf { it !== this && !it.isFinishing && !it.isDestroyed && it.taskId != taskId }?.let { android.util.Log.i("GhostHome", "closing a second Home"); it.finishAndRemoveTask() }
        shown = java.lang.ref.WeakReference(this)
        // Start on the first item of the first row.
        tabRequest = "Home!" to System.nanoTime()
        if (savedInstanceState == null) handleIntent(intent)

        // Under Multiview with app panes, Home draws nothing (MultiViewActivity.hasApps):
        // the window can be see-through for that.
        window.setFormat(android.graphics.PixelFormat.TRANSLUCENT)
        setContent {
            val hideForMultiview by MultiViewActivity.hasApps
            LaunchedEffect(hideForMultiview) {
                window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(
                    if (hideForMultiview) android.graphics.Color.TRANSPARENT else androidx.core.content.ContextCompat.getColor(this@MainActivity, R.color.ghost_bg)))
            }
            if (hideForMultiview) return@setContent
            val v = online.ghostnode.tvlauncher.ui.UiState.version
            GhostTheme(Color(accent), remember(v) { prefs.uiScale / 100f }, remember(v) { online.ghostnode.tvlauncher.ui.UiState.opts(prefs) }) {
                if (showSettings) SettingsScreen(prefs, settingsPage, onAccent = { accent = it }, onClose = { showSettings = false; refreshKey++ })
                else {
                    // Back on Home does nothing (a launcher has nowhere to go back to).
                    BackHandler { }
                    HomeRoot(prefs, refreshKey, tabRequest, onOpenSettings = { showSettings = true },
                        onOpenSettingsPage = { settingsPage = it to System.nanoTime(); showSettings = true })
                }
                PqRestore.todo?.let { list -> key(list) { PqWorker(restore = true, inputs = list) { PqRestore.todo = null } } }
            }
        }
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(shizukuReady)
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // Pressing Home while already on Home: close settings, back to the Home tab.
        // Home pressed: always the Home tab, scrolled back to the top (like Google TV).
        // With a Jellyfin pop-up open, Home just closes it: back to where you were on Home.
        if (intent.hasCategory(Intent.CATEGORY_HOME)) {
            if (online.ghostnode.tvlauncher.ui.JellyfinPopup.isOpen) online.ghostnode.tvlauncher.ui.JellyfinPopup.close()
            else { showSettings = false; tabRequest = "Home!" to System.nanoTime() }
        }
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.getIntExtra(PackageInstaller.EXTRA_STATUS, -999) == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            // Only the system installer's confirm screen: Home is open to every app, so an
            // intent handed in here could otherwise launch anything, ours included, as Ghost TV.
            (intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))?.let {
                val target = runCatching { packageManager.resolveActivity(it, 0)?.activityInfo?.packageName }.getOrNull()
                val installer = target != null && target != packageName &&
                    (it.action == "android.content.pm.action.CONFIRM_INSTALL" || target.contains("packageinstaller"))
                if (installer) online.ghostnode.tvlauncher.core.Open.start(it, this)
                else android.util.Log.w("GhostHome", "ignored an install hand-off to $target")
            }
        }
        // adb shell am start -n online.ghostnode.tvlauncher/.MainActivity --ez force_update true
        if (intent?.getBooleanExtra("force_update", false) == true) Updater.maybeCheck(this, force = true)
        if (intent?.getBooleanExtra("open_settings", false) == true) showSettings = true
        // Testing over adb: am start -n online.ghostnode.tvlauncher/.MainActivity --es play_id <jellyfin item id> [--el play_ticks N]
        // Used once: removed so a recreated activity doesn't start it again.
        if (intent?.getBooleanExtra("resume_player", false) == true) { intent.removeExtra("resume_player"); PlayerActivity.resume() }
        intent?.getStringExtra("play_id")?.let { intent.removeExtra("play_id"); PlayerActivity.start(this, it, intent.getLongExtra("play_ticks", 0)) }
        intent?.getStringExtra("web_id")?.let { intent.removeExtra("web_id"); online.ghostnode.tvlauncher.ui.JellyfinPopup.details(it) }
        intent?.getStringExtra("settings_page")?.let { settingsPage = it to System.nanoTime() }
        intent?.getStringExtra("tab")?.let { t ->
            if (t == "Settings") showSettings = true else { showSettings = false; tabRequest = t to System.nanoTime() }
        }
    }

    /** Back from another app (player, an app, ...): Home again, first item of the first row. */
    override fun onRestart() {
        super.onRestart()
        if (!showSettings) tabRequest = "Home!" to System.nanoTime()
    }

    // Live updates from Jellyfin only while Home is on screen.
    override fun onStart() { super.onStart(); JellyfinLive.start(Prefs(this)) }
    override fun onStop() { JellyfinLive.stop(); PqRestore.todo = null; super.onStop() }

    override fun onResume() {
        super.onResume()
        GhostLog.ensureRunning(this)
        RunningApps.dropDead(this)
        MultiViewActivity.closeIfOpen(this) // Home pressed while in Multiview: Multiview ends
        PqRestore.check(this) // Multiview's picture settings, put back behind Home
        refreshKey++ // pick up installed/removed apps and new Jellyfin items
        // Self-heal: Home takeover enabled but the service isn't running.
        ui.postDelayed({
            if (SystemActions.isHomeKeyServiceOn(this) && !HomeKeyService.running) SystemActions.rebindKeyService()
            else SystemActions.ensureKeyService(this)
        }, 3000)
        ui.post(updateLoop)
    }

    override fun onPause() {
        ui.removeCallbacks(updateLoop)
        super.onPause()
    }
}
