package online.ghostnode.tvlauncher

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * A small "Claude is using the TV" badge in the top-right corner, shown while Claude is
 * testing on the TV over adb, so you know the remote isn't the only one pressing buttons.
 *
 *   adb shell am broadcast -a online.ghostnode.tvlauncher.AGENT --ez on true   (show)
 *   adb shell am broadcast -a online.ghostnode.tvlauncher.AGENT --ez on false  (hide)
 *
 * Only the adb shell can send it (DUMP permission), not other apps. Goes away by itself
 * after 10 minutes without a new "on", so it can never get stuck on screen.
 */
object AgentBadge {
    const val ACTION = "online.ghostnode.tvlauncher.AGENT"
    private const val TIMEOUT_MS = 10 * 60_000L
    private val main = Handler(Looper.getMainLooper())
    private var view: View? = null
    private var pulse: ObjectAnimator? = null
    private val autoHide = Runnable { hide() }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.getBooleanExtra("on", true)) show() else hide()
        }
    }

    fun register(ctx: Context) {
        val f = IntentFilter(ACTION)
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(receiver, f, android.Manifest.permission.DUMP, null, Context.RECEIVER_EXPORTED)
            else ctx.registerReceiver(receiver, f, android.Manifest.permission.DUMP, null)
        }.onFailure { Log.w("GhostAgent", "register", it) }
    }

    fun unregister(ctx: Context) { runCatching { ctx.unregisterReceiver(receiver) }; hide() }

    private fun dp(c: Context, v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.resources.displayMetrics).toInt()

    fun show() { main.post {
        main.removeCallbacks(autoHide); main.postDelayed(autoHide, TIMEOUT_MS)
        if (view != null) return@post
        val svc = HeadsUp.service ?: return@post
        try {
            val wm = svc.getSystemService(WindowManager::class.java)
            val dot = View(svc).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#D97757")) }
            }
            val text = TextView(svc).apply {
                text = "Claude is using the TV"
                setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
            }
            val pill = LinearLayout(svc).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply { cornerRadius = dp(svc, 20f).toFloat(); setColor(Color.parseColor("#CC101114")) }
                setPadding(dp(svc, 12f), dp(svc, 6f), dp(svc, 14f), dp(svc, 6f))
                addView(dot, LinearLayout.LayoutParams(dp(svc, 9f), dp(svc, 9f)).apply { marginEnd = dp(svc, 8f) })
                addView(text)
                alpha = 0f
            }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT).apply {
                gravity = Gravity.TOP or Gravity.END; x = dp(svc, 16f); y = dp(svc, 12f)
            }
            wm.addView(pill, lp); view = pill
            pill.animate().alpha(1f).setDuration(250).start()
            pulse = ObjectAnimator.ofFloat(dot, View.ALPHA, 1f, 0.25f).apply {
                duration = 900; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE; start()
            }
            Log.i("GhostAgent", "badge on")
        } catch (t: Throwable) { Log.w("GhostAgent", "badge failed", t) }
    } }

    fun hide() { main.post {
        main.removeCallbacks(autoHide)
        pulse?.cancel(); pulse = null
        val v = view ?: return@post; view = null
        val wm = HeadsUp.service?.getSystemService(WindowManager::class.java)
        v.animate().alpha(0f).setDuration(250).withEndAction { runCatching { wm?.removeView(v) } }.start()
        Log.i("GhostAgent", "badge off")
    } }
}
