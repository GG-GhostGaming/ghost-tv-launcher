package online.ghostnode.tvlauncher

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView

/**
 * Hides app panes being set up (an app opens full screen, becomes a window, restarts, moves):
 * a picture of the screen as it was just before, shown over everything (an accessibility
 * overlay of Ghost TV's key service) until the app is in its pane. The picture comes from the
 * shell's `screencap`, so app windows already in panes are in it too (HDMI, on the video
 * plane, shows black meanwhile). Nested and parallel uses share one cover.
 */
object LaunchCover {
    private const val TAG = "GhostCover"
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var view: View? = null
    /** Up now (keys pressed meanwhile are kept for Multiview, see [hold]). */
    val up: Boolean get() = view != null
    private val held = java.util.concurrent.ConcurrentLinkedQueue<Int>()

    /**
     * A remote key pressed while the cover is up (an app is opening behind it and would get
     * it): kept, and given to Multiview once the cover is down, so you can carry on choosing.
     */
    fun hold(code: Int) { if (held.size < 12) held.add(code) }
    private var users = 0
    private val lock = Any()
    private var failsafeFired = false
    private val failsafe = Runnable { synchronized(lock) { users = 0 }; failsafeFired = true; remove() }
    private val removeLater = Runnable { remove() }

    /** Runs [block] (off the main thread) with the cover up. */
    fun <T> during(ctx: Context, block: () -> T): T {
        show(ctx)
        try { return block() } finally { hide() }
    }

    private fun show(ctx: Context) {
        val first = synchronized(lock) { users++ == 0 }
        if (!first) return
        // Still up from the pane just set up (it lingers a moment): keep that one. Taking a new
        // picture meant uncovering, then covering again a second later.
        val kept = java.util.concurrent.CountDownLatch(1)
        var reuse = false
        main.post {
            if (view != null) { main.removeCallbacks(removeLater); main.removeCallbacks(failsafe); main.postDelayed(failsafe, 25_000); reuse = true }
            kept.countDown()
        }
        kept.await(2, java.util.concurrent.TimeUnit.SECONDS)
        if (reuse) { Log.i(TAG, "cover kept"); return }
        val bmp = runCatching {
            // Straight from the shell as text (a file the shell writes isn't readable here).
            val t0 = android.os.SystemClock.uptimeMillis()
            val r = ShizukuShell.exec("screencap -p | base64")
            val bytes = android.util.Base64.decode(r.out, android.util.Base64.DEFAULT)
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            val sample = if (o.outWidth > 2000) 2 else 1
            val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            Log.i(TAG, "screencap ${bytes.size} B ${o.outWidth}x${o.outHeight} in ${android.os.SystemClock.uptimeMillis() - t0} ms: ${if (b == null) "no picture" else "ok"}")
            b
        }.onFailure { Log.w(TAG, "screencap", it) }.getOrNull()
        val done = java.util.concurrent.CountDownLatch(1)
        main.post {
            try {
                val svc = HeadsUp.service
                if (svc != null && view == null) {
                    val wm = svc.getSystemService(WindowManager::class.java)
                    val v = ImageView(svc).apply {
                        scaleType = ImageView.ScaleType.FIT_XY
                        if (bmp != null) setImageBitmap(bmp) else setBackgroundColor(android.graphics.Color.BLACK)
                    }
                    val lp = WindowManager.LayoutParams(
                        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                        PixelFormat.OPAQUE).apply { gravity = Gravity.TOP or Gravity.START }
                    wm.addView(v, lp); view = v
                    // The agent badge goes back on top of the cover.
                    AgentBadge.raise()
                }
                main.removeCallbacks(failsafe); main.postDelayed(failsafe, 25_000)
            } catch (t: Throwable) { Log.w(TAG, "show", t) }
            done.countDown()
        }
        done.await(2, java.util.concurrent.TimeUnit.SECONDS)
        Log.i(TAG, "cover up")
    }

    private fun hide() {
        val last = synchronized(lock) { users = (users - 1).coerceAtLeast(0); users == 0 }
        // A moment for the window to settle where it now is, and for the next pane (if one
        // is being set up right after) to take the cover over.
        if (last) main.postDelayed(removeLater, 700)
    }

    private fun remove() {
        main.post {
            if (synchronized(lock) { users } > 0 && view != null && !failsafeFired) return@post
            failsafeFired = false
            main.removeCallbacks(failsafe); main.removeCallbacks(removeLater)
            val v = view ?: return@post
            view = null
            runCatching { v.context.getSystemService(WindowManager::class.java).removeView(v) }
            Log.i(TAG, "cover down")
            val keys = generateSequence { held.poll() }.toList()
            if (keys.isNotEmpty()) kotlin.concurrent.thread {
                // To Multiview (Ghost TV's own window, so no permission is needed), once it's in front.
                Thread.sleep(250)
                val inst = android.app.Instrumentation()
                Log.i(TAG, "keys pressed while covered, now: ${keys.joinToString { android.view.KeyEvent.keyCodeToString(it) }}")
                for (k in keys) { runCatching { inst.sendKeyDownUpSync(k) }; Thread.sleep(120) }
            }
        }
    }
}
