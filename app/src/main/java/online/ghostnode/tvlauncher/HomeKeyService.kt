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
        /** Probe: log focus moves inside apps (agent hook "focusprobe"). */
        @Volatile var focusProbe = false
        @Volatile var me: HomeKeyService? = null
        /** Set by Settings while waiting for the user to press a button. */
        @Volatile var captureListener: ((Int) -> Unit)? = null
        /** While now < this, don't bounce away from Google TV (user asked to open it). */
        @Volatile var allowGoogleHomeUntil = 0L
        /** Last remote keys seen (newest first), shown in Settings → Remote buttons. */
        val recent = java.util.concurrent.ConcurrentLinkedDeque<String>()
        private const val LONG_MS = 500L
        /** TCL's TV button (the little TV icon): not a standard key code. */
        const val KEY_TV = 4001
        private const val GTV_HOME = "com.google.android.apps.tv.launcherx.home.HomeActivity"
    }

    private lateinit var remaps: Remaps
    private var downConsumed = HashSet<Int>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        running = true
        me = this
        online.ghostnode.tvlauncher.core.Events.start(this)
        HeadsUp.service = this
        remaps = Remaps(this)
        ShizukuKeeper.watch(this)
        // After an update/crash: a Google Home now-playing session left over (its screen ends up in front).
        CastDecoy.sweep()
        // "Claude is using the TV" badge, switched on/off over adb while testing.
        AgentBadge.register(this)
        // Samsung-style wake animation on every wake-up (see PowerAnim).
        PowerAnim.register(this)
        // The remote's power button through Ghost TV (sleep animation first; see PowerKey).
        PowerKey.register(this)
        // Navigation sounds, and a volume of its own for notifications, the assistant...
        online.ghostnode.tvlauncher.core.NavSounds.apply(this)
        online.ghostnode.tvlauncher.core.SoundLevels.start(this)
        // The volume bar with those levels, and Google TV's app switched on just for Gemini's answers.
        VolumePanel.start(this)
        online.ghostnode.tvlauncher.core.GeminiLend.start(this)
        // The phone companion app (Ghost Remote) connects here.
        RemoteServer.start(this)
        // The a11y service starts at boot even before Home is shown: start the logger as soon as Shizuku is up.
        online.ghostnode.tvlauncher.core.Events.shellReady.watch("HomeKeyService", now = true) { ready -> if (ready) android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ GhostLog.ensureRunning(this); kotlin.concurrent.thread { SystemActions.applyPower(Prefs(this)); if (Prefs(this).reachableOff) online.ghostnode.tvlauncher.core.Power.reachableWhileOff(true) } }, 3000) }
        serviceInfo = serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_VIEW_FOCUSED or AccessibilityEvent.TYPE_VIEW_SCROLLED
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        Log.i(TAG, "service connected")
        // Quick Share receiver (phones on the same network see the TV).
        QuickShare.start(this)
        // After an update/restart Google TV may already be in front: take Home back.
        if (rootInActiveWindow?.packageName == SystemActions.GTV &&
            SystemClock.uptimeMillis() > allowGoogleHomeUntil) openHome()
    }

    /** Probe: a tap at (x, y) on screen, as a finger would. */
    fun tap(x: Float, y: Float): Boolean {
        val path = android.graphics.Path().apply { moveTo(x, y) }
        val g = android.accessibilityservice.GestureDescription.Builder()
            .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 60)).build()
        return dispatchGesture(g, null, null)
    }

    override fun onDestroy() { QuickShare.stop(); me = null; AgentBadge.unregister(this); PowerAnim.unregister(this); PowerKey.unregister(this); running = false; HeadsUp.service = null; super.onDestroy() }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // A text field got focus: a connected phone remote can bring up its keyboard.
        if (event?.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED) event.source?.takeIf { it.isEditable }?.let { n ->
            RemoteServer.inputFocused(if (n.isShowingHintText) "" else n.text?.toString() ?: "")
        }
        if (event != null && event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (focusProbe) {
                val r = android.graphics.Rect(); event.source?.getBoundsInScreen(r)
                Log.i("GhostFocus", "${AccessibilityEvent.eventTypeToString(event.eventType)} ${event.packageName} ${event.className} $r win=${event.windowId}")
            }
            // Inside a phone app's Multiview pane: ring what's focused (FocusRing).
            if (event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED && MultiViewActivity.inAppPane)
                event.packageName?.toString()?.let { FocusRing.focused(this, it, event.source) }
            if (event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED && MultiViewActivity.inAppPane)
                event.packageName?.toString()?.let { FocusRing.scrolled(this, it) }
            return
        }
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        event.packageName?.toString()?.let { online.ghostnode.tvlauncher.core.Events.frontApp.set(it) }
        // An app in a Multiview pane opened a new window (a player): put it in its pane quickly.
        if (MultiViewActivity.running && event.packageName != packageName) AppWindows.poke()
        // The Cast screen pushed itself in front of Ghost TV's player (see PlayerActivity.castCameUp).
        if (event.packageName == CastDecoy.CAST_PKG) { PlayerActivity.current?.castCameUp(); return }
        if (event.packageName == SystemActions.GTV && (event.className == GTV_HOME || event.className == "$GTV_HOME".replace("HomeActivity", "VanillaModeHomeActivity")) &&
            SystemClock.uptimeMillis() > allowGoogleHomeUntil) {
            Log.i(TAG, "Google TV home came up; bouncing to Ghost TV")
            openHome()
        }
    }

    private val heldKeys = setOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BACK)

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        val e = event ?: return false
        val code = e.keyCode
        if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0)
        { Log.i(TAG, "key ${KeyEvent.keyCodeToString(code)} ($code) scan=${e.scanCode} dev=${e.deviceId}")
            recent.addFirst("${Remaps.keyName(code)} ($code)"); while (recent.size > 12) recent.pollLast() }

        // The remote's power button, remapped to STEM_1 by our key layout while the TV is on.
        if (code == KeyEvent.KEYCODE_STEM_1 && e.deviceId != android.view.KeyCharacterMap.VIRTUAL_KEYBOARD) { PowerKey.onKey(this, e); return true }

        // While the volume bar is up: the gear opens its levels, which then have the arrows, OK and Back.
        if (captureListener == null && VolumePanel.key(e)) return true

        online.ghostnode.tvlauncher.core.NavSounds.key(this, e)

        // Quick Share asking "accept?": OK / → / Back answer it, whatever app is in front.
        if (QuickShare.promptKey(code, e.action == KeyEvent.ACTION_DOWN)) return true

        captureListener?.let { l ->
            if (e.action == KeyEvent.ACTION_UP) { captureListener = null; l(code) }
            return true
        }

        // Multiview setting up an app pane behind the cover: the app opening would get the keys.
        // Arrows, OK and Back are kept for Multiview instead (given to it when the cover is down).
        if (LaunchCover.up && MultiViewActivity.running && !MultiViewActivity.inAppPane && e.deviceId != android.view.KeyCharacterMap.VIRTUAL_KEYBOARD &&
            code in heldKeys) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) LaunchCover.hold(code)
            return true
        }

        // TCL turns its TV button into a Guide key of its own right after: that one is ours too.
        if (code == KEY_TV) tvKeyAt = SystemClock.uptimeMillis()
        else if (code == KeyEvent.KEYCODE_GUIDE && SystemClock.uptimeMillis() - tvKeyAt < 1500 && remaps.get(code) == null) return true

        // The remote's Settings (gear) button opens the Ghost TV quick panel unless remapped.
        // The TV button opens Multiview unless remapped.
        // A Recents / app-switch button, if the remote has one, opens the app switcher.
        val action = remaps.get(code) ?: when (code) {
            // The TCL remote's gear sends NOTIFICATION, not SETTINGS.
            KeyEvent.KEYCODE_SETTINGS, KeyEvent.KEYCODE_NOTIFICATION -> "sys:quickpanel"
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
                    // In a Multiview app pane Back is the app's own Back, like anywhere else;
                    // the remote's Multiview (TV) button is the way back out to Multiview.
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
    @Volatile private var homeLongFired = false
    private var backDown = false
    @Volatile private var backLongFired = false
    private val backHold = Runnable {
        if (backDown && !backLongFired) { backLongFired = true; AppSwitcherActivity.open(this) }
    }
    private val homeHold = Runnable {
        if (homeDown && !homeLongFired) { homeLongFired = true; SystemActions.openQuickPanel(this) }
    }

    private fun openHome() { online.ghostnode.tvlauncher.core.Open.home(this) }
}
