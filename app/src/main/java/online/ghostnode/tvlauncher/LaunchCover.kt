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
    private var view: View? = null
    private var users = 0
    private val lock = Any()
    private val failsafe = Runnable { synchronized(lock) { users = 0 }; remove() }

    /** Runs [block] (off the main thread) with the cover up. */
    fun <T> during(ctx: Context, block: () -> T): T {
        show(ctx)
        try { return block() } finally {
            // Give the window a moment to draw where it now is before uncovering.
            Thread.sleep(350)
            hide()
        }
    }

    private fun show(ctx: Context) {
        val first = synchronized(lock) { users++ == 0 }
        if (!first) return
        val bmp = runCatching {
            val dir = ctx.getExternalFilesDir(null) ?: return@runCatching null
            val f = java.io.File(dir, "cover.png")
            f.delete()
            val t0 = android.os.SystemClock.uptimeMillis()
            val r = ShizukuShell.exec("screencap -p '${f.absolutePath}' 2>&1")
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.absolutePath, o)
            val sample = if (o.outWidth > 2000) 2 else 1
            BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
                ?.also { b ->
                    val px = listOf(b.getPixel(b.width / 4, b.height / 4), b.getPixel(b.width / 2, b.height / 2), b.getPixel(b.width * 3 / 4, b.height * 3 / 4))
                    Log.i(TAG, "screencap ${f.length()} B ${o.outWidth}x${o.outHeight} in ${android.os.SystemClock.uptimeMillis() - t0} ms, px ${px.joinToString { Integer.toHexString(it) }} ${r.out.take(120)}")
                }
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
        if (last) remove()
    }

    private fun remove() {
        main.post {
            main.removeCallbacks(failsafe)
            val v = view ?: return@post
            view = null
            runCatching { v.context.getSystemService(WindowManager::class.java).removeView(v) }
            Log.i(TAG, "cover down")
        }
    }
}
