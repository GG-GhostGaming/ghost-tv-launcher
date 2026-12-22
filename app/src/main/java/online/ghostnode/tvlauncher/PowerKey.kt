package online.ghostnode.tvlauncher

import android.content.Context
import android.content.Intent
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent

/**
 * The remote's power button through Ghost TV, without root.
 *
 * Android (and TCL's hook, which only takes system apps) turns the TV off on POWER before any
 * app sees it. But Android lets an app offer key layouts, and a layout may remap a button:
 * res/raw/ghost_power.kcm turns the remote's POWER (scancodes 116/152) into KEYCODE_STEM_1,
 * which reaches our accessibility service. A press then plays the sleep animation and Ghost TV
 * turns the TV off itself; holding it opens the quick panel (Turn off, Restart...).
 *
 * Only while the TV is on: asleep, a remapped key neither wakes the TV (TCL wakes on power keys
 * only) nor reaches apps. So the layout comes off just before the TV sleeps (and on any screen
 * off), and goes back on once the screen is on: the button wakes the TV as always.
 *
 * Set as the shell over Shizuku: the remote is no full keyboard, which the newer keyboard
 * settings only allow, so settings_new_keyboard_ui=false brings back Android's older per-device
 * layouts (IInputManager 19 = setCurrentKeyboardLayoutForInputDevice, 22 = remove). Covers
 * the external remotes (Bluetooth, the phone remote) and the TV's IR receiver: TCL's remote sends
 * its power button over IR only, even while everything else goes over Bluetooth. The button on the
 * TV itself (rtk_keypad) is never touched, so there is always one that works.
 * Undone by the setting's switch (layouts removed, the flag deleted).
 */
object PowerKey {
    private const val TAG = "GhostPowerKey"
    const val LAYOUT = "online.ghostnode.tvlauncher/online.ghostnode.tvlauncher.PowerKeyLayouts/ghost_power"
    private const val HOLD_MS = 800L

    /** Applying, releasing and sleeping one at a time, in order: never a remap left on by a race. */
    private val work = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "powerkey").apply { isDaemon = true } }
    /** Going to sleep until then: more presses (people press twice) and remaps wait. */
    @Volatile private var sleepingUntil = 0L

    private val main = Handler(Looper.getMainLooper())
    private var svc: HomeKeyService? = null
    private var watches: List<online.ghostnode.tvlauncher.core.Events.Watch> = emptyList()
    private var down = false
    private var held = false
    /** Remapped right now (as far as we know). */
    @Volatile var applied = false; private set

    fun enabled(ctx: Context) = Prefs(ctx).powerKey

    fun register(s: HomeKeyService) {
        svc = s
        if (watches.isNotEmpty()) return
        val ev = online.ghostnode.tvlauncher.core.Events
        ev.start(s)
        watches = listOf(
            // Not screenOn: TCL can send that broadcast seconds after the screen is really on.
            ev.awake.watch("PowerKey") { on ->
                if (!enabled(s)) return@watch
                sleepingUntil = 0
                if (on) { main.removeCallbacks(reapply); main.postDelayed(reapply, 400) } else release(s)
            },
            // The remote reconnecting (or the phone remote appearing) is a new input device.
            ev.inputAdded.watch("PowerKey") { main.removeCallbacks(reapply); main.postDelayed(reapply, 1500) },
            // Shizuku coming up (after boot, or after it restarted): remap again.
            ev.shellReady.watch("PowerKey", now = true) { ready -> if (ready) { main.removeCallbacks(reapply); main.postDelayed(reapply, 3000) } },
        )
    }

    fun unregister(s: HomeKeyService) {
        watches.forEach { it.stop() }; watches = emptyList()
        // Without the service nobody would turn the TV off: give the button back.
        release(s)
        svc = null
    }

    private val reapply = Runnable { svc?.let { if (enabled(it)) { if (interactive(it)) apply(it) else release(it) } } }

    private fun interactive(ctx: Context) = ctx.getSystemService(PowerManager::class.java)?.isInteractive == true

    private fun targets(ctx: Context): List<InputDevice> {
        val im = ctx.getSystemService(InputManager::class.java) ?: return emptyList()
        val out = ArrayList<InputDevice>()
        for (id in im.inputDeviceIds) {
            val d = im.getInputDevice(id) ?: continue
            val keys = d.hasKeys(KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_STEM_1)
            if (!d.isVirtual && (d.isExternal || isIr(d)) && d.supportsSource(InputDevice.SOURCE_KEYBOARD) && (keys[0] || keys[1])) out.add(d)
        }
        return out
    }

    /** The TV's built-in IR receiver ("venus_IR_input"). */
    private fun isIr(d: InputDevice) = !d.isExternal && d.name.contains("_IR_")

    /** What Android now makes of the power button on [d]: STEM_1 when remapped. */
    private fun powerOn(d: InputDevice) = if (android.os.Build.VERSION.SDK_INT >= 33) d.getKeyCodeForKeyLocation(KeyEvent.KEYCODE_POWER) else -1

    private fun call(code: Int, d: InputDevice) =
        "service call input $code i32 1 s16 ${d.descriptor} i32 ${d.vendorId} i32 ${d.productId} s16 $LAYOUT >/dev/null"

    /** Remap the remotes' power button (screen on, feature on, Shizuku up). */
    fun apply(ctx: Context) {
        if (!enabled(ctx) || !ShizukuShell.isRunning() || !ShizukuShell.hasPermission()) return
        work.execute { runCatching {
            // Asked again here: the TV may have gone to sleep while this waited its turn.
            if (!interactive(ctx) || android.os.SystemClock.uptimeMillis() < sleepingUntil) return@execute
            val ds = targets(ctx)
            if (ds.isEmpty()) { Log.i(TAG, "no remote with a power button"); return@execute }
            val r = ShizukuShell.exec("settings put global settings_new_keyboard_ui false; " + ds.joinToString("; ") { call(19, it) })
            applied = r.code == 0
            Log.i(TAG, "power button through Ghost TV on ${ds.joinToString { it.name }}: ${r.code}")
            if (!interactive(ctx)) releaseNow(ctx)
        }.onFailure { Log.w(TAG, "apply", it) } }
    }

    /** Give the remotes their own POWER back (on screen off, switched off). */
    fun release(ctx: Context, then: String? = null) { work.execute { runCatching { releaseNow(ctx, then) }.onFailure { Log.w(TAG, "release", it) } } }

    /** On the worker: layouts off, then [then], in one shell so nothing gets between. */
    private fun releaseNow(ctx: Context, then: String? = null): Boolean {
        val cmd = (targets(ctx).map { call(22, it) } + listOfNotNull(then)).joinToString("; ")
        applied = false
        if (cmd.isEmpty() || !ShizukuShell.isRunning() || !ShizukuShell.hasPermission()) return false
        return ShizukuShell.exec(cmd).code == 0
    }

    /**
     * The one way Ghost TV turns the TV off: the button gets its POWER back first (or it couldn't
     * turn the TV on again), then sleep. Background thread; false when the shell isn't available.
     */
    fun sleepNow(ctx: Context): Boolean {
        sleepingUntil = android.os.SystemClock.uptimeMillis() + 5000
        val ok = runCatching { work.submit(java.util.concurrent.Callable { releaseNow(ctx, "input keyevent KEYCODE_SLEEP") }).get() }.getOrDefault(false)
        // Still on after all that (something kept it awake): the button is ours again.
        main.removeCallbacks(reapply); main.postDelayed(reapply, 5500)
        // The TV stays on: don't leave the animation's black up.
        if (!ok) PowerAnim.hide()
        return ok
    }

    /** Switched off in Settings: layouts removed and Android's keyboard setting back to its default. */
    fun disable(ctx: Context) = release(ctx, "settings delete global settings_new_keyboard_ui >/dev/null")

    /** The remapped power button, from the accessibility service. Always consumed. */
    fun onKey(s: HomeKeyService, e: KeyEvent) {
        when (e.action) {
            KeyEvent.ACTION_DOWN -> if (e.repeatCount == 0 && !down) {
                down = true; held = false
                main.removeCallbacks(hold); main.postDelayed(hold, HOLD_MS)
            }
            KeyEvent.ACTION_UP -> {
                main.removeCallbacks(hold)
                if (down && !held && android.os.SystemClock.uptimeMillis() >= sleepingUntil) sleep(s)
                down = false; held = false
            }
        }
    }

    private val hold = Runnable { held = true; svc?.let { SystemActions.openQuickPanel(it) } }

    /** The sleep animation, then the button back to normal (so it wakes the TV) and off. */
    fun sleep(ctx: Context) {
        Log.i(TAG, "power button: sleep animation, then off")
        sleepingUntil = android.os.SystemClock.uptimeMillis() + 5000
        PowerAnim.sleepThen(ctx) {
            if (!sleepNow(ctx)) {
                sleepingUntil = 0
                Log.w(TAG, "couldn't turn the TV off: no Shizuku")
                online.ghostnode.tvlauncher.core.Notify.toast("Couldn't turn the TV off: Shizuku isn't running. Use the button on the TV.", long = true)
                ShizukuKeeper.watch(ctx)
            }
        }
    }

    fun status(ctx: Context): String = "enabled=${enabled(ctx)} applied=$applied targets=" +
        targets(ctx).joinToString { "${it.name}: POWER is ${KeyEvent.keyCodeToString(powerOn(it))}" }
}
