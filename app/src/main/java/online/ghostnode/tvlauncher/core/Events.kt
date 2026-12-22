package online.ghostnode.tvlauncher.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import online.ghostnode.tvlauncher.ShizukuShell
import java.util.concurrent.CopyOnWriteArrayList

/**
 * One place that watches the TV and tells everyone who asked. Instead of each part keeping its
 * own listener (and its own idea of whether the screen is on), parts subscribe here by name;
 * the log lists every subscriber, so what reacts to what is never a guess.
 *
 *   Events.screenOn.watch("PowerKey") { on -> ... }
 *
 * Every [Signal] holds its current value (read it any time) and calls its watchers on the main
 * thread when it changes. A watcher runs only for changes after it subscribed, unless it asks
 * for [Signal.watch]'s `now`, which also runs it once at once with the current value.
 */
object Events {
    private const val TAG = "GhostEvents"
    private val main = Handler(Looper.getMainLooper())

    /** The screen is on (the TV is awake). */
    val screenOn = Signal("screenOn", true)
    /** The TV is really awake, straight from the power manager: TCL can send the screen-on
     *  broadcast (so [screenOn]) seconds late; the display changing tells at once. */
    val awake = Signal("awake", true)
    /** Shizuku is up and Ghost TV may use it, so [Shell] works. */
    val shellReady = Signal("shellReady", false)
    /** The app in front (its package), from the accessibility service. */
    val frontApp = Signal("frontApp", "")
    /** How many paired phones (Ghost Remote) are connected. */
    val phones = Signal("phones", 0)
    /** Counts input devices plugged in or connected (a remote reconnecting, the phone's virtual remote). */
    val inputAdded = Signal("inputAdded", 0)

    class Signal<T>(val name: String, initial: T) {
        @Volatile var value: T = initial
            private set
        private val watchers = CopyOnWriteArrayList<Pair<String, (T) -> Unit>>()

        /** Calls [fn] on every change; with [now] also once right away. Returns the way to stop. */
        fun watch(who: String, now: Boolean = false, fn: (T) -> Unit): Watch {
            val w = who to fn
            watchers += w
            Log.i(TAG, "$who watches $name")
            if (now) onMain { fn(value) }
            return Watch { if (watchers.remove(w)) Log.i(TAG, "$who stopped watching $name") }
        }

        /** Sets the value; watchers hear of it only when it changed (or [always]). */
        fun set(v: T, always: Boolean = false) {
            if (!always && v == value) return
            value = v
            onMain { for ((who, fn) in watchers) runCatching { fn(v) }.onFailure { Log.w(TAG, "$who failed on $name", it) } }
        }

        /** Blocks this (background) thread until [test] holds, or [timeoutMs] passes. */
        fun await(timeoutMs: Long = Long.MAX_VALUE, test: (T) -> Boolean): Boolean {
            if (test(value)) return true
            val lock = Object()
            val w = watch("await") { synchronized(lock) { lock.notifyAll() } }
            try {
                val until = if (timeoutMs == Long.MAX_VALUE) Long.MAX_VALUE else System.currentTimeMillis() + timeoutMs
                synchronized(lock) {
                    while (!test(value)) {
                        val left = until - System.currentTimeMillis()
                        if (left <= 0) return false
                        lock.wait(left.coerceAtMost(60_000))
                    }
                }
                return true
            } finally { w.stop() }
        }

        override fun toString() = "$name=$value (${watchers.joinToString { it.first }})"
    }

    fun interface Watch { fun stop() }

    private fun onMain(f: () -> Unit) { if (Looper.myLooper() == Looper.getMainLooper()) f() else main.post(f) }

    @Volatile private var started = false

    /** Starts watching the TV (once; the accessibility service and Home call it). */
    fun start(ctx: Context) {
        if (started) return
        started = true
        val app = ctx.applicationContext
        Ghost.init(app)
        screenOn.set(app.getSystemService(PowerManager::class.java)?.isInteractive != false)
        app.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) = when (i.action) {
                Intent.ACTION_SCREEN_ON -> { screenOn.set(true); checkAwake(app) }
                Intent.ACTION_SCREEN_OFF -> { screenOn.set(false); checkAwake(app) }
                else -> {}
            }
        }, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON) })
        checkAwake(app)
        app.getSystemService(android.hardware.display.DisplayManager::class.java)?.registerDisplayListener(object : android.hardware.display.DisplayManager.DisplayListener {
            override fun onDisplayAdded(id: Int) {}
            override fun onDisplayRemoved(id: Int) {}
            override fun onDisplayChanged(id: Int) = checkAwake(app)
        }, main)
        app.getSystemService(InputManager::class.java)?.registerInputDeviceListener(object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(id: Int) = inputAdded.set(inputAdded.value + 1)
            override fun onInputDeviceRemoved(id: Int) {}
            override fun onInputDeviceChanged(id: Int) {}
        }, main)
        val check = { shellReady.set(ShizukuShell.isRunning() && ShizukuShell.hasPermission()) }
        rikka.shizuku.Shizuku.addBinderReceivedListenerSticky { check() }
        rikka.shizuku.Shizuku.addBinderDeadListener { shellReady.set(false) }
        rikka.shizuku.Shizuku.addRequestPermissionResultListener { _, _ -> check() }
        Log.i(TAG, "watching the TV")
    }

    private fun checkAwake(app: Context) { awake.set(app.getSystemService(PowerManager::class.java)?.isInteractive != false) }

    /** Every signal, its value and who watches it (for the log and adb checks). */
    fun dump() = listOf(screenOn, awake, shellReady, frontApp, phones, inputAdded).joinToString("\n")
}
