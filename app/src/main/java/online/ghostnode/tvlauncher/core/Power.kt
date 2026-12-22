package online.ghostnode.tvlauncher.core

import android.os.PowerManager
import android.os.SystemClock
import online.ghostnode.tvlauncher.PowerAnim

/** The TV's power: on or off, wake, sleep (with Ghost TV's sleep animation), restart. */
object Power {
    val isOn: Boolean get() = Ghost.app.getSystemService(PowerManager::class.java)?.isInteractive == true

    /** Wakes the TV as the power button would. Returns at once. */
    fun wake() = Shell.async("input keyevent KEYCODE_WAKEUP")

    /** Wakes the TV and waits (background thread) until the screen is on, up to [timeoutMs]. */
    fun wakeAndWait(timeoutMs: Long = 10_000): Boolean {
        if (isOn) return true
        Shell.run("input keyevent KEYCODE_WAKEUP")
        val until = SystemClock.uptimeMillis() + timeoutMs
        while (!isOn && SystemClock.uptimeMillis() < until) Thread.sleep(100)
        return isOn
    }

    /** Sleep animation (when on in Settings), then off. */
    fun sleep() = PowerAnim.sleepThen(Ghost.app) { Shell.run("input keyevent KEYCODE_SLEEP") }

    fun restart() = Shell.async("svc power reboot")

    /**
     * Keeps Ghost TV on the network while the TV is off: Android's Low Power Standby otherwise cuts
     * it off the moment the screen goes off (only Cast, the Google remote service and a few others
     * are exempt), so no phone could reach it. Not kept by the TV across restarts: applied again
     * whenever the shell comes up. Background thread.
     */
    fun reachableWhileOff(on: Boolean): Boolean {
        val out = Shell.tool("standbyexempt ${Ghost.app.packageName}" + if (on) "" else " off") ?: return false
        android.util.Log.i("GhostPower", "reachable while off: $on -> ${out.take(160)}")
        return out.startsWith("OK")
    }
}
