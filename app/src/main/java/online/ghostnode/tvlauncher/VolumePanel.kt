package online.ghostnode.tvlauncher

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import online.ghostnode.tvlauncher.core.Events
import online.ghostnode.tvlauncher.core.NavSounds
import online.ghostnode.tvlauncher.core.SoundLevels

/**
 * The volume bar, over any app, and the level of each kind of sound behind it.
 *
 * The volume buttons themselves stay the TV's: it handles them before any app sees them, and
 * draws its own bar. This one comes up when the volume changed and lies over TCL's. It never
 * takes the focus, so everything else on the remote keeps going to the app. Only while it's up,
 * the Menu (three lines) or gear button opens the levels; then the arrows, OK and Back are the panel's until
 * Back, or [LIST_MS] without a press. Any other button closes it and does its own thing.
 */
object VolumePanel {
    private const val TAG = "GhostVolume"
    private const val BAR_MS = 6000L
    private const val LIST_MS = 10_000L
    /** The gear (the TCL remote's sends NOTIFICATION, others SETTINGS) and Menu (4514: TCL's own code for it). */
    private val OPEN_KEYS = setOf(KeyEvent.KEYCODE_NOTIFICATION, KeyEvent.KEYCODE_SETTINGS, KeyEvent.KEYCODE_MENU, 4514)
    private const val MUSIC = AudioManager.STREAM_MUSIC

    private val ui = Handler(Looper.getMainLooper())
    private var view: PanelView? = null
    private var list = false
    private var row = 0
    private var quietUntil = 0L
    private val swallowed = HashSet<Int>()
    private val before = HashMap<String, Int>()   // levels to go back to after OK muted one

    private class Row(val name: String, val level: () -> Int, val muted: () -> Boolean, val step: (Int) -> Unit, val ok: () -> Unit)
    private var rows = emptyList<Row>()

    /** Ghost TV is about to set the volume itself (its own slider, picture on picture): no bar for that. */
    fun quiet() { quietUntil = SystemClock.uptimeMillis() + 700 }

    /** Once, from the key service. */
    fun start(ctx: Context) {
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) != MUSIC) return
                if (i.hasExtra("android.media.EXTRA_VOLUME_STREAM_VALUE") &&
                    i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", 0) == i.getIntExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", -1)) return
                changed()
            }
        }
        ctx.registerReceiver(r, IntentFilter("android.media.VOLUME_CHANGED_ACTION").apply { addAction("android.media.STREAM_MUTE_CHANGED_ACTION") })
        // Turning on and off sets the volume too.
        Events.awake.watch("VolumePanel") { quietUntil = SystemClock.uptimeMillis() + 4000; close() }
    }

    private fun changed() {
        view?.let { it.invalidate(); if (!list) arm() ; return }
        val s = HeadsUp.service ?: return
        if (!Prefs(s).volumePanel || !Events.awake.value || SystemClock.uptimeMillis() < quietUntil) return
        list = false
        attach()
    }

    /** The levels, straight away (from the bar, or the phone remote). False when the bar isn't up. */
    fun expand(): Boolean {
        val s = HeadsUp.service ?: return false
        if (view == null || list) return list
        val p = Prefs(s); val am = s.getSystemService(AudioManager::class.java)
        fun mainStep(dir: Int) { am.adjustStreamVolume(MUSIC, dir, 0) }
        rows = listOf(Row("TV volume", { am.getStreamVolume(MUSIC) * 100 / am.getStreamMaxVolume(MUSIC).coerceAtLeast(1) }, { am.isStreamMute(MUSIC) },
            { mainStep(if (it > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER) }, { mainStep(AudioManager.ADJUST_TOGGLE_MUTE) })) +
            SoundLevels.Kind.entries.map { k ->
                level(k.key, k.title, { p.soundLevel(k.key) }) { p.setSoundLevel(k.key, it); SoundLevels.apply(); if (k == SoundLevels.Kind.Alerts) sample { AgentBadge.chime() } }
            } +
            level("nav", "Navigation sounds", { if (p.navSounds) p.navSoundLevel else 0 }) {
                p.navSounds = it > 0; if (it > 0) p.navSoundLevel = it
                NavSounds.apply(s); sample { NavSounds.sample() }
            }
        list = true; row = 0
        attach()
        return true
    }

    private fun level(key: String, name: String, get: () -> Int, set: (Int) -> Unit) = Row(name, get, { get() == 0 },
        { val v = (get() + it * 10).coerceIn(0, 100); if (v != get()) set(v) },
        { val v = get(); if (v > 0) { before[key] = v; set(0) } else set(before[key] ?: 100) })

    private var pendingSample: Runnable? = null
    /** What a level sounds like, once its changes pause. */
    private fun sample(play: () -> Unit) {
        pendingSample?.let(ui::removeCallbacks)
        pendingSample = Runnable(play).also { ui.postDelayed(it, 350) }
    }

    /** Every remote press, from the key service. True: it was the panel's. */
    fun key(e: KeyEvent): Boolean {
        val code = e.keyCode
        if (e.action == KeyEvent.ACTION_UP) { if (code == held) stopHold(); return swallowed.remove(code) }
        if (e.action != KeyEvent.ACTION_DOWN || view == null) return false
        if (e.repeatCount > 0) return code in swallowed
        if (!list) {
            if (code !in OPEN_KEYS) return false
            if (!expand()) return false
        } else when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> row = (row - 1).coerceAtLeast(0)
            KeyEvent.KEYCODE_DPAD_DOWN -> row = (row + 1).coerceAtMost(rows.size - 1)
            KeyEvent.KEYCODE_DPAD_LEFT -> hold(code, -1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> hold(code, 1)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> rows[row].ok()
            KeyEvent.KEYCODE_BACK, in OPEN_KEYS -> close()
            else -> { close(); return false }
        }
        swallowed += code
        view?.invalidate()
        if (view != null) arm()
        return true
    }

    // Android makes key repeats after the key service, so a held arrow is repeated here.
    private var held = 0
    private var holdStep = 0
    private val repeat = object : Runnable {
        override fun run() {
            if (held == 0 || !list) return
            rows[row].step(holdStep); view?.invalidate(); arm()
            ui.postDelayed(this, if (row == 0) 60 else 160)
        }
    }
    private fun hold(code: Int, by: Int) {
        rows[row].step(by)
        held = code; holdStep = by
        ui.removeCallbacks(repeat); ui.postDelayed(repeat, 450)
    }
    private fun stopHold() { held = 0; ui.removeCallbacks(repeat) }

    private val timeout = Runnable { close() }
    private fun arm() { ui.removeCallbacks(timeout); ui.postDelayed(timeout, if (list) LIST_MS else BAR_MS) }

    private fun attach() {
        val s = HeadsUp.service ?: return
        val wm = s.getSystemService(WindowManager::class.java)
        val old = view
        val px = s.resources.displayMetrics.widthPixels / 1920f
        val v = PanelView(s, px)
        // The bar covers TCL's (x 1750-1836, y 340-740 on a 1920 screen).
        val w = if (list) 700 else 116; val h = if (list) 150 + rows.size * 84 else 520
        val lp = WindowManager.LayoutParams((w * px).toInt(), (h * px).toInt(), WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.END; x = ((1920 - 1850) * px).toInt(); y = ((if (list) 240 else 320) * px).toInt() }
        runCatching { wm.addView(v, lp); view = v }.onFailure { Log.w(TAG, "panel", it); return }
        old?.let { runCatching { wm.removeView(it) } }
        Log.i(TAG, if (list) "levels" else "bar")
        arm()
    }

    private fun close() {
        ui.removeCallbacks(timeout); stopHold(); list = false
        val v = view ?: return; view = null
        val wm = HeadsUp.service?.getSystemService(WindowManager::class.java)
        v.animate().alpha(0f).setDuration(180).withEndAction { runCatching { wm?.removeView(v) } }.start()
    }

    @SuppressLint("ViewConstructor")
    private class PanelView(ctx: Context, val px: Float) : View(ctx) {
        private val am = ctx.getSystemService(AudioManager::class.java)
        private val accent = Prefs(ctx).accent.toInt() or 0xFF000000.toInt()
        private val expanded = list
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val bold = Typeface.create("sans-serif-medium", Typeface.NORMAL)

        private fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, align: Paint.Align = Paint.Align.LEFT) {
            p.color = color; p.textSize = size; p.textAlign = align; p.typeface = bold
            c.drawText(s, x, y, p)
        }
        private fun rect(c: Canvas, l: Float, t: Float, r: Float, b: Float, radius: Float, color: Int) {
            p.color = color; c.drawRoundRect(l, t, r, b, radius, radius, p)
        }

        override fun onDraw(c: Canvas) {
            c.scale(px, px)   // everything below is on the 1920 grid
            if (expanded) drawList(c) else drawBar(c)
        }

        private fun drawBar(c: Canvas) {
            val vol = am.getStreamVolume(MUSIC); val max = am.getStreamMaxVolume(MUSIC).coerceAtLeast(1)
            val mute = am.isStreamMute(MUSIC)
            rect(c, 0f, 0f, 116f, 520f, 40f, 0xFF202124.toInt())
            text(c, if (mute) "Mute" else "$vol", 58f, 58f, 30f, -1, Paint.Align.CENTER)
            rect(c, 52f, 84f, 64f, 354f, 6f, 0x40FFFFFF)
            if (!mute && vol > 0) rect(c, 52f, 354f - 270f * vol / max, 64f, 354f, 6f, accent)
            speaker(c, 58f, 396f, mute || vol == 0)
            rect(c, 24f, 434f, 92f, 436f, 1f, 0x33FFFFFF)
            text(c, "☰ or ⚙", 58f, 472f, 23f, -1, Paint.Align.CENTER)
            text(c, "for levels", 58f, 498f, 18f, 0xB3FFFFFF.toInt(), Paint.Align.CENTER)
        }

        private fun speaker(c: Canvas, x: Float, y: Float, off: Boolean) {
            p.color = -1
            c.drawPath(Path().apply {
                moveTo(x - 18, y - 6); lineTo(x - 9, y - 6); lineTo(x + 1, y - 15); lineTo(x + 1, y + 15); lineTo(x - 9, y + 6); lineTo(x - 18, y + 6); close()
            }, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 3f
            if (off) { c.drawLine(x + 7, y - 6, x + 19, y + 6, p); c.drawLine(x + 19, y - 6, x + 7, y + 6, p) }
            else { c.drawArc(x - 6, y - 8, x + 10, y + 8, -50f, 100f, false, p); c.drawArc(x - 13, y - 15, x + 17, y + 15, -50f, 100f, false, p) }
            p.style = Paint.Style.FILL
        }

        private fun drawList(c: Canvas) {
            val h = 150f + rows.size * 84f
            rect(c, 0f, 0f, 700f, h, 36f, 0xF5202124.toInt())
            text(c, "Volume", 40f, 58f, 32f, -1)
            rows.forEachIndexed { i, r ->
                val y = 84f + i * 84f; val on = i == row
                if (on) rect(c, 18f, y, 682f, y + 78f, 22f, -1)
                val fg = if (on) 0xFF202124.toInt() else -1
                val v = r.level(); val off = r.muted()
                text(c, r.name, 42f, y + 34f, 25f, fg)
                text(c, if (off) "Off" else "$v", 658f, y + 34f, 25f, fg, Paint.Align.RIGHT)
                rect(c, 42f, y + 50f, 658f, y + 58f, 4f, if (on) 0x33000000 else 0x40FFFFFF)
                if (!off && v > 0) rect(c, 42f, y + 50f, 42f + 616f * v / 100f, y + 58f, 4f, if (on) fg else accent)
            }
            text(c, "◀ ▶ change  ·  OK mute  ·  Back close", 42f, h - 24f, 21f, 0xB3FFFFFF.toInt())
        }
    }
}
