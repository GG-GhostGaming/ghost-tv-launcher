package online.ghostnode.tvlauncher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
 * layouts (IInputManager 19 = setCurrentKeyboardLayoutForInputDevice, 22 = remove). External
 * remotes only (Bluetooth, the phone remote); the TV's own button and the IR remote keep POWER.
 * Undone by the setting's switch (layouts removed, the flag deleted).
 */
object PowerKey {
    private const val TAG = "GhostPowerKey"
    const val LAYOUT = "online.ghostnode.tvlauncher/online.ghostnode.tvlauncher.PowerKeyLayouts/ghost_power"
    private const val HOLD_MS = 800L

    private val main = Handler(Looper.getMainLooper())
    private var svc: HomeKeyService? = null
    private var receiver: BroadcastReceiver? = null
    private var devListener: InputManager.InputDeviceListener? = null
    private var down = false
    private var held = false
    /** Remapped right now (as far as we know). */
    @Volatile var applied = false; private set

    fun enabled(ctx: Context) = Prefs(ctx).powerKey

    fun register(s: HomeKeyService) {
        svc = s
        if (receiver != null) return
        receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (!enabled(c)) return
                when (i.action) {
                    Intent.ACTION_SCREEN_OFF -> release(c)
                    Intent.ACTION_SCREEN_ON -> { main.removeCallbacks(reapply); main.postDelayed(reapply, 400) }
                }
            }
        }
        s.registerReceiver(receiver, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON) })
        // The remote reconnecting (or the phone remote appearing) is a new input device.
        devListener = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(id: Int) { main.removeCallbacks(reapply); main.postDelayed(reapply, 1500) }
            override fun onInputDeviceRemoved(id: Int) {}
            override fun onInputDeviceChanged(id: Int) {}
        }
        s.getSystemService(InputManager::class.java)?.registerInputDeviceListener(devListener, main)
    }

    fun unregister(s: HomeKeyService) {
        receiver?.let { runCatching { s.unregisterReceiver(it) } }; receiver = null
        devListener?.let { l -> runCatching { s.getSystemService(InputManager::class.java)?.unregisterInputDeviceListener(l) } }; devListener = null
        // Without the service nobody would turn the TV off: give the button back.
        release(s)
        svc = null
    }

    private val reapply = Runnable { svc?.let { if (interactive(it)) apply(it) } }

    private fun interactive(ctx: Context) = ctx.getSystemService(PowerManager::class.java)?.isInteractive == true

    private fun targets(ctx: Context): List<InputDevice> {
        val im = ctx.getSystemService(InputManager::class.java) ?: return emptyList()
        val out = ArrayList<InputDevice>()
        for (id in im.inputDeviceIds) {
            val d = im.getInputDevice(id) ?: continue
            val keys = d.hasKeys(KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_STEM_1)
            if (!d.isVirtual && d.isExternal && d.supportsSource(InputDevice.SOURCE_KEYBOARD) && (keys[0] || keys[1])) out.add(d)
        }
        return out
    }

    private fun call(code: Int, d: InputDevice) =
        "service call input $code i32 1 s16 ${d.descriptor} i32 ${d.vendorId} i32 ${d.productId} s16 $LAYOUT >/dev/null"

    /** Remap the remotes' power button (screen on, feature on, Shizuku up). */
    fun apply(ctx: Context) {
        if (!enabled(ctx) || !ShizukuShell.isRunning() || !ShizukuShell.hasPermission()) return
        val ds = targets(ctx)
        if (ds.isEmpty()) { Log.i(TAG, "no remote with a power button"); return }
        kotlin.concurrent.thread {
            val r = ShizukuShell.exec("settings put global settings_new_keyboard_ui false; " + ds.joinToString("; ") { call(19, it) })
            applied = r.code == 0
            Log.i(TAG, "power button through Ghost TV on ${ds.joinToString { it.name }}: ${r.code}")
        }
    }

    /** Give the remotes their own POWER back (before sleeping, on screen off, switched off). */
    fun release(ctx: Context, then: String? = null) {
        val ds = targets(ctx)
        val cmd = (ds.map { call(22, it) } + listOfNotNull(then)).joinToString("; ")
        applied = false
        if (cmd.isEmpty() || !ShizukuShell.isRunning()) return
        kotlin.concurrent.thread { ShizukuShell.exec(cmd) }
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
                if (down && !held) sleep(s)
                down = false; held = false
            }
        }
    }

    private val hold = Runnable { held = true; svc?.let { SystemActions.openQuickPanel(it) } }

    /** The sleep animation, then the button back to normal (so it wakes the TV) and off. */
    fun sleep(ctx: Context) {
        Log.i(TAG, "power button: sleep animation, then off")
        PowerAnim.sleepThen(ctx) { release(ctx, "input keyevent KEYCODE_SLEEP") }
    }

    fun status(ctx: Context): String = "enabled=${enabled(ctx)} applied=$applied targets=" +
        targets(ctx).joinToString { "${it.name} ${it.descriptor} ${it.vendorId}:${it.productId}" }
}
