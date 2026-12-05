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
        private const val GTV_HOME = "com.google.android.apps.tv.launcherx.home.HomeActivity"
    }

    private lateinit var remaps: Remaps
    private var downConsumed = HashSet<Int>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        running = true
        remaps = Remaps(this)
        serviceInfo = serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        }
        Log.i(TAG, "service connected")
        // After an update/restart Google TV may already be in front: take Home back.
        if (rootInActiveWindow?.packageName == SystemActions.GTV &&
            SystemClock.uptimeMillis() > allowGoogleHomeUntil) openHome()
    }

    override fun onDestroy() { running = false; super.onDestroy() }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        if (event.packageName == SystemActions.GTV && event.className == GTV_HOME &&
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

        // The remote's Settings (gear) button opens the Ghost TV quick panel unless remapped.
        val action = remaps.get(code) ?: if (code == KeyEvent.KEYCODE_SETTINGS) "sys:quickpanel" else null
        val handle = action != null || code == KeyEvent.KEYCODE_HOME
        if (!handle) return false
        if (e.action == KeyEvent.ACTION_DOWN) { downConsumed.add(code); return true }
        if (e.action == KeyEvent.ACTION_UP && downConsumed.remove(code)) {
            if (action != null) Remaps.perform(this, action) else openHome()
        }
        return true
    }

    private fun openHome() {
        startActivity(Intent(this, MainActivity::class.java)
            .addCategory(Intent.CATEGORY_HOME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    }
}
