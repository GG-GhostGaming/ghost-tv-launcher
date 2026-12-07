package online.ghostnode.tvlauncher

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator

/**
 * A ring around whatever has the remote's focus inside a phone/tablet app in a Multiview pane.
 * Phone apps are made for touch: most draw nothing to show what's focused, so moving around
 * them with the arrows was blind. TV apps draw their own focus, so they get none.
 *
 * Drawn by the accessibility service ([HomeKeyService]) in an overlay that takes no keys or
 * touches: it hears each focus move (with the focused view's on-screen box, already scaled
 * into the pane) and also checks a few times a second, since scrolling moves the focused
 * view without a new focus event. Clipped to the pane; gone as soon as you leave it.
 */
object FocusRing {
    private const val TAG = "GhostRing"
    private val main = Handler(Looper.getMainLooper())
    private var view: RingView? = null
    /** The app pane being followed (its package), or null. */
    @Volatile private var pkg: String? = null
    private val tv = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /** Whether [p] gets a ring: a phone/tablet app in the pane you're in. */
    private fun wanted(ctx: Context, p: String?): Boolean =
        p != null && MultiViewActivity.running && MultiViewActivity.inAppPane && AppWindows.active == p &&
            !tv.getOrPut(p) { Apps.isTv(ctx, p) }

    /** A focus move inside [p] (from the service): ring it now. */
    fun focused(ctx: Context, p: String, node: AccessibilityNodeInfo?) {
        if (!wanted(ctx, p)) return
        val r = Rect().also { node?.getBoundsInScreen(it) }
        main.post { follow(ctx, p); place(ctx, r) }
    }

    /** Start following [p]'s focus (you went into its pane). */
    fun follow(ctx: Context, p: String) {
        main.post {
            if (pkg == p) return@post
            pkg = p
            main.removeCallbacks(tick); main.postDelayed(tick, 200)
            Log.i(TAG, "following $p")
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            val svc = HomeKeyService.me
            val p = pkg
            if (svc == null || !wanted(svc, p)) { stop(); return }
            // Where the focus is now (it may have scrolled), in any window: the app's own or a
            // dialog/player window it opened in the pane.
            val n = runCatching { svc.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
            if (n != null && n.packageName?.toString() == p) place(svc, Rect().also { n.getBoundsInScreen(it) })
            else hideRing()
            main.postDelayed(this, 250)
        }
    }

    private fun stop() {
        main.removeCallbacks(tick)
        if (pkg != null) Log.i(TAG, "stopped following $pkg")
        pkg = null
        hideRing()
    }

    /** Puts the ring at [r] (screen px), clipped to the pane; hides it for nothing or the whole pane. */
    private fun place(ctx: Context, r: Rect) {
        val p = pkg ?: return
        val pane = AppWindows.paneOf(p)?.let { Rect(it[0], it[1], it[2], it[3]) }
        if (r.isEmpty || pane == null) { hideRing(); return }
        // The whole pane focused (the app's root or a full-size list) says nothing: no ring.
        val inPane = Rect(r).apply { if (!intersect(pane)) setEmpty() }
        if (inPane.isEmpty || inPane.width() * inPane.height() > pane.width() * pane.height() * 0.85) { hideRing(); return }
        val v = view ?: add(ctx) ?: return
        v.clip.set(pane)
        v.moveTo(RectF(r).apply { inset(-5f, -5f) })
    }

    private fun add(ctx: Context): RingView? = runCatching {
        val svc = HomeKeyService.me ?: return null
        val wm = svc.getSystemService(WindowManager::class.java)
        val v = RingView(svc, Prefs(ctx).accent.toInt())
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START; title = "GhostFocusRing" }
        wm.addView(v, lp); view = v
        AgentBadge.raise()
        v
    }.onFailure { Log.w(TAG, "add", it) }.getOrNull()

    private fun hideRing() {
        val v = view ?: return
        view = null
        runCatching { v.context.getSystemService(WindowManager::class.java).removeView(v) }
    }

    /** Hide now (Multiview ended or came back on top). */
    fun clear() { main.post { stop() } }

    private class RingView(ctx: Context, color: Int) : View(ctx) {
        val clip = Rect()
        private var cur: RectF? = null
        private var anim: ValueAnimator? = null
        private val d = ctx.resources.displayMetrics.density
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 3f * d; this.color = color or 0xFF000000.toInt()
        }
        private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 7f * d; this.color = (color and 0x00FFFFFF) or 0x55000000
        }
        private val dark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 1.5f * d; this.color = 0xAA000000.toInt()
        }

        fun moveTo(to: RectF) {
            val from = cur
            if (from == null) { cur = to; invalidate(); return }
            if (from == to) return
            anim?.cancel()
            val start = RectF(from)
            anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 110; interpolator = DecelerateInterpolator()
                addUpdateListener {
                    val f = it.animatedValue as Float
                    cur = RectF(start.left + (to.left - start.left) * f, start.top + (to.top - start.top) * f,
                        start.right + (to.right - start.right) * f, start.bottom + (to.bottom - start.bottom) * f)
                    invalidate()
                }
                start()
            }
        }

        override fun onDraw(c: Canvas) {
            val r = cur ?: return
            c.save()
            c.clipRect(clip)
            val rad = 8f * d
            c.drawRoundRect(r, rad, rad, glow)
            c.drawRoundRect(r, rad, rad, stroke)
            // A thin dark edge inside, so the ring shows on white backgrounds too.
            val inner = RectF(r).apply { inset(2.5f * d, 2.5f * d) }
            c.drawRoundRect(inner, rad, rad, dark)
            c.restore()
        }
    }
}
