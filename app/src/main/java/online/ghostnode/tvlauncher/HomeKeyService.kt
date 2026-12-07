package online.ghostnode.tvlauncher

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * Remote-control interceptor.
 *
 * 1. Home: TCL's window manager always starts Google TV on Home ("startDockOrHome"),
 *    ignoring the chosen Home app. We catch the Home key here when the system lets
 *    accessibility see it, and as a backup we watch for Google TV's HomeActivity
 *    coming to the front and immediately bring Ghost TV back.
 * 2. Button remapping: any remote key with a mapping in [Remaps] runs that action.
 * 3. Capture: Settings can ask for "the next key pressed" to build a mapping.
 */
class HomeKeyService : AccessibilityService() {
    companion object {
        private const val TAG = "GhostKeys"
        @Volatile var running = false; private set
        /** Set by Settings while waiting for the user to press a button. */
        @Volatile var captureListener: ((Int) -> Unit)? = null
        /** While now < this, don't bounce away from Google TV (user asked to open it). */
        @Volatile var allowGoogleHomeUntil = 0L
        /** Last remote keys seen (newest first), shown in Settings → Remote buttons. */
        val recent = java.util.concurrent.ConcurrentLinkedDeque<String>()
        private const val LONG_MS = 500L
        /** A second Back within this goes to the app in a Multiview pane; else Back leaves the pane. */
        private const val PANE_BACK_MS = 400L
        /** TCL's TV button (the little TV icon): not a standard key code. */
        const val KEY_TV = 4001
        private const val GTV_HOME = "com.google.android.apps.tv.launcherx.home.HomeActivity"
    }

    private lateinit var remaps: Remaps
    private var downConsumed = HashSet<Int>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        running = true
        HeadsUp.service = this
        remaps = Remaps(this)
        ShizukuKeeper.watch(this)
        // After an update/crash: a Google Home now-playing session left over (its screen ends up in front).
        CastDecoy.sweep()
        // "Claude is using the TV" badge, switched on/off over adb while testing.
        AgentBadge.register(this)
        // The a11y service starts at boot even before Home is shown: start the logger as soon as Shizuku is up.
        rikka.shizuku.Shizuku.addBinderReceivedListenerSticky { android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ GhostLog.ensureRunning(this); kotlin.concurrent.thread { SystemActions.applyPower(Prefs(this)) } }, 3000) }
        serviceInfo = serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        }
        Log.i(TAG, "service connected")
        // After an update/restart Google TV may already be in front: take Home back.
        if (rootInActiveWindow?.packageName == SystemActions.GTV &&
            SystemClock.uptimeMillis() > allowGoogleHomeUntil) openHome()
    }

    override fun onDestroy() { AgentBadge.unregister(this); running = false; HeadsUp.service = null; super.onDestroy() }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        // The Cast screen pushed itself in front of Ghost TV's player (see PlayerActivity.castCameUp).
        if (event.packageName == CastDecoy.CAST_PKG) { PlayerActivity.current?.castCameUp(); return }
        if (event.packageName == SystemActions.GTV && (event.className == GTV_HOME || event.className == "$GTV_HOME".replace("HomeActivity", "VanillaModeHomeActivity")) &&
            SystemClock.uptimeMillis() > allowGoogleHomeUntil) {
            Log.i(TAG, "Google TV home came up; bouncing to Ghost TV")
            openHome()
        }
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        val e = event ?: return false
        val code = e.keyCode
        if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0)
        { Log.i(TAG, "key ${KeyEvent.keyCodeToString(code)} ($code) scan=${e.scanCode} dev=${e.deviceId}")
            recent.addFirst("${Remaps.keyName(code)} ($code)"); while (recent.size > 12) recent.pollLast() }

        captureListener?.let { l ->
            if (e.action == KeyEvent.ACTION_UP) { captureListener = null; l(code) }
            return true
        }

        // TCL turns its TV button into a Guide key of its own right after: that one is ours too.
        if (code == KEY_TV) tvKeyAt = SystemClock.uptimeMillis()
        else if (code == KeyEvent.KEYCODE_GUIDE && SystemClock.uptimeMillis() - tvKeyAt < 1500 && remaps.get(code) == null) return true

        // The remote's Settings (gear) button opens the Ghost TV quick panel unless remapped.
        // The TV button opens Multiview unless remapped.
        // A Recents / app-switch button, if the remote has one, opens the app switcher.
        val action = remaps.get(code) ?: when (code) {
            KeyEvent.KEYCODE_SETTINGS -> "sys:quickpanel"
            KeyEvent.KEYCODE_APP_SWITCH -> "sys:recents"
            KEY_TV -> "sys:multiview"
            else -> null
        }

        // Back: press = Back (sent when the button comes up), hold = app switcher.
        // Only the remote's own Back (not injected ones), and only while not remapped.
        if (code == KeyEvent.KEYCODE_BACK && action == null && e.deviceId != android.view.KeyCharacterMap.VIRTUAL_KEYBOARD) {
            when (e.action) {
                KeyEvent.ACTION_DOWN -> if (e.repeatCount == 0 && !backDown) {
                    backDown = true; backLongFired = false
                    handler.removeCallbacks(backHold); handler.postDelayed(backHold, LONG_MS)
                }
                KeyEvent.ACTION_UP -> {
                    handler.removeCallbacks(backHold)
                    // In a Multiview app pane: Back comes back to Multiview (the app keeps going;
                    // going back inside it instead stopped its video, menu by menu). Back twice
                    // quickly is the app's own Back, for its menus.
                    if (backDown && !backLongFired && MultiViewActivity.inAppPane) {
                        if (paneBackPending) { handler.removeCallbacks(leavePane); paneBackPending = false; performGlobalAction(GLOBAL_ACTION_BACK) }
                        else { paneBackPending = true; handler.postDelayed(leavePane, PANE_BACK_MS) }
                        backDown = false; backLongFired = false; return true
                    }
                    if (backDown && !backLongFired) performGlobalAction(GLOBAL_ACTION_BACK)
                    backDown = false; backLongFired = false
                }
            }
            return true
        }

        // Home, like Google TV: press = Home screen (scrolled to the top), hold = quick settings.
        if (code == KeyEvent.KEYCODE_HOME) {
            when (e.action) {
                KeyEvent.ACTION_DOWN -> {
                    // The remote sends no key repeats for Home, so a timer decides "held":
                    // the panel opens while the button is still down, like Google TV.
                    if (e.repeatCount == 0 && !homeDown) {
                        homeDown = true; homeLongFired = false
                        handler.removeCallbacks(homeHold)
                        handler.postDelayed(homeHold, LONG_MS)
                    }
                }
                KeyEvent.ACTION_UP -> {
                    handler.removeCallbacks(homeHold)
                    if (!homeLongFired) {
                        if (action != null) Remaps.perform(this, action) else openHome()
                    }
                    homeDown = false; homeLongFired = false
                }
            }
            return true
        }

        if (action == null) return false
        if (e.action == KeyEvent.ACTION_DOWN) { downConsumed.add(code); return true }
        if (e.action == KeyEvent.ACTION_UP && downConsumed.remove(code)) Remaps.perform(this, action)
        return true
    }

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var homeDown = false
    @Volatile private var tvKeyAt = 0L
    private var paneBackPending = false
    private val leavePane = Runnable {
        paneBackPending = false
        if (MultiViewActivity.inAppPane) { MultiViewActivity.inAppPane = false; MultiViewActivity.open(this) }
    }
    @Volatile private var homeLongFired = false
    private var backDown = false
    @Volatile private var backLongFired = false
    private val backHold = Runnable {
        if (backDown && !backLongFired) { backLongFired = true; AppSwitcherActivity.open(this) }
    }
    private val homeHold = Runnable {
        if (homeDown && !homeLongFired) { homeLongFired = true; SystemActions.openQuickPanel(this) }
    }

    private fun openHome() {
        startActivity(Intent(this, MainActivity::class.java)
            .addCategory(Intent.CATEGORY_HOME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    }
}
