package online.ghostnode.tvlauncher

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator

/**
 * Samsung-style sleep and wake (Tizen 5.5, as in the reference video, measured frame by frame
 * at 0.1 s). Wake: a thin full-width line in the middle of a black screen brightens, thickens,
 * opens to a full white screen and fades away onto the picture (1.5 s). Sleep: the screen
 * flashes white and closes to the middle line, which dims out (1.15 s).
 *
 * Wake plays on every wake-up (remote, HDMI-CEC...): a black cover goes up when the screen
 * goes off, so the first thing shown on waking is black, then the animation. Sleep plays only
 * when Ghost TV puts the TV to sleep ([sleepThen]): the quick panel's Turn off, and the
 * remote's power button, which [PowerKey] remaps so it reaches Ghost TV first.
 *
 * Drawn in the accessibility service's overlay layer, above everything including video.
 */
object PowerAnim {
    private const val TAG = "GhostPower"

    // Keyframes every 100 ms: height of the white band (fraction of the screen) and its
    // whiteness (alpha of white over the picture). Outside the band: black.
    private val WAKE_BAND = floatArrayOf(0.01f, 0.03f, 0.055f, 0.08f, 0.14f, 0.26f, 0.58f, 0.77f, 0.86f, 0.90f, 0.93f, 0.95f, 0.97f, 1f, 1f, 1f)
    private val WAKE_WHITE = floatArrayOf(0.60f, 0.71f, 0.78f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 0.93f, 0.75f, 0.56f, 0.40f, 0.22f, 0f)
    private val SLEEP_BAND = floatArrayOf(1f, 1f, 0.90f, 0.81f, 0.60f, 0.27f, 0.17f, 0.10f, 0.056f, 0.033f, 0.022f, 0.022f, 0f)
    private val SLEEP_WHITE = floatArrayOf(0f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 0.65f, 0f)

    // Each keyframe's length. The reference's 100 ms played too fast on this TV, so it's
    // stretched (wake ~2.1 s, sleep ~1.7 s), and waking holds black a moment first: the
    // panel's backlight comes up a little after the screen-on broadcast, which hid the start.
    private const val STEP_MS = 140L
    private const val WAKE_HOLD_MS = 450L

    private val main = Handler(Looper.getMainLooper())
    private var view: Anim? = null
    private var watch: online.ghostnode.tvlauncher.core.Events.Watch? = null
    private var svc: HomeKeyService? = null
    @Volatile var playing = false; private set
    /** Black is up and the wake animation hasn't been started for it yet. Main thread. */
    private var covered = false
    private val wakeRun = Runnable { play(WAKE_BAND, WAKE_WHITE, endBlack = false) { hide() } }

    fun enabled(ctx: Context) = Prefs(ctx).powerAnim

    fun register(s: HomeKeyService) {
        svc = s
        if (watch != null) return
        online.ghostnode.tvlauncher.core.Events.start(s)
        watch = online.ghostnode.tvlauncher.core.Events.screenOn.watch("PowerAnim") { on ->
            if (!enabled(s)) hide()
            else if (on) { Log.i(TAG, "screen on"); wake() }
            else { Log.i(TAG, "screen off: black cover up for the wake animation"); cover() }
        }
    }

    fun unregister(s: HomeKeyService) {
        watch?.stop(); watch = null
        hide(); svc = null
    }

    /** Ghost TV putting the TV to sleep: the animation first (when on and possible), then [sleep]. */
    fun sleepThen(ctx: Context, sleep: () -> Unit) {
        if (!enabled(ctx) || svc == null) { kotlin.concurrent.thread { sleep() }; return }
        main.post {
            play(SLEEP_BAND, SLEEP_WHITE, endBlack = true) { Log.i(TAG, "sleep animation done"); kotlin.concurrent.thread { sleep() } }
        }
    }

    /** Black, held: put up as the screen goes off so waking starts from black. */
    private fun cover(): Boolean = main.post {
        val v = ensureView() ?: return@post
        main.removeCallbacks(wakeRun); covered = true
        v.anim?.cancel(); v.band = 0f; v.white = 0f; v.invalidate()
        // Safety: if the screen comes back on without our hearing of it, don't stay black.
        main.removeCallbacks(watchdog); main.postDelayed(watchdog, 3000)
    }

    private val watchdog = object : Runnable {
        override fun run() {
            val v = view ?: return
            val pm = svc?.getSystemService(PowerManager::class.java)
            if (pm?.isInteractive == true && covered) { Log.w(TAG, "screen on, broadcast not here yet"); wake() }
            else if (v.isAttachedToWindow) main.postDelayed(this, 3000)
        }
    }

    /** adb test hook: play one without sleeping ("wake" or "sleep"). */
    fun test(which: String): Boolean = main.post {
        if (which == "sleep") play(SLEEP_BAND, SLEEP_WHITE, endBlack = true) { main.postDelayed({ hide() }, 800) }
        else { cover(); main.postDelayed({ wake() }, 600) }
    }

    /**
     * Once per sleep: the screen-on broadcast and the watchdog both notice the TV waking (TCL's
     * broadcast can also come seconds late), and a second start would cut the first one off.
     */
    private fun wake(): Boolean = main.post {
        if (!covered) return@post
        covered = false
        main.removeCallbacks(watchdog); main.removeCallbacks(wakeRun); main.postDelayed(wakeRun, WAKE_HOLD_MS)
    }

    private fun play(band: FloatArray, white: FloatArray, endBlack: Boolean, done: () -> Unit) {
        val v = ensureView() ?: run { done(); return }
        v.anim?.cancel()
        playing = true
        val steps = band.size - 1
        Log.i(TAG, if (endBlack) "sleep animation starts" else "wake animation starts")
        v.anim = ValueAnimator.ofFloat(0f, steps.toFloat()).apply {
            duration = steps * STEP_MS
            interpolator = LinearInterpolator()
            addUpdateListener { a ->
                val t = a.animatedValue as Float
                v.band = lerp(band, t); v.white = lerp(white, t); v.invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                var cancelled = false
                override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    playing = false
                    if (endBlack) { v.band = 0f; v.white = 0f; v.invalidate() }
                    if (!cancelled) done()
                }
            })
            start()
        }
    }

    private fun lerp(k: FloatArray, t: Float): Float {
        val i = t.toInt().coerceIn(0, k.size - 1); val j = (i + 1).coerceAtMost(k.size - 1)
        return k[i] + (k[j] - k[i]) * (t - i)
    }

    fun hide(): Boolean = main.post {
        main.removeCallbacks(watchdog); main.removeCallbacks(wakeRun); covered = false
        view?.let { v -> v.anim?.cancel(); runCatching { (v.context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v) } }
        view = null; playing = false
    }

    private fun ensureView(): Anim? {
        view?.let { return it }
        val s = svc ?: return null
        val wm = s.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val v = Anim(s)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT)
        return runCatching { wm.addView(v, lp); view = v; v }.onFailure { Log.w(TAG, "overlay", it) }.getOrNull()
    }

    /** Black everywhere but a full-width band in the middle, white at [white] over the picture. */
    private class Anim(ctx: Context) : View(ctx) {
        var band = 0f
        var white = 0f
        var anim: ValueAnimator? = null
        private val black = Paint().apply { color = Color.BLACK }
        private val light = Paint()
        override fun onDraw(c: Canvas) {
            val h = height.toFloat(); val w = width.toFloat()
            val bh = (h * band).coerceAtLeast(if (band > 0f) 2f else 0f)
            val top = (h - bh) / 2f
            if (top > 0f) { c.drawRect(0f, 0f, w, top, black); c.drawRect(0f, top + bh, w, h, black) }
            if (bh > 0f) { light.color = Color.argb((white * 255).toInt().coerceIn(0, 255), 255, 255, 255); c.drawRect(0f, top, w, top + bh, light) }
        }
    }
}
