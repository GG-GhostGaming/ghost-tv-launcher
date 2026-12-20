package online.ghostnode.tvlauncher

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.service.notification.StatusBarNotification
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Notification pop-ups. Google TV's Home app draws these; with it switched off
 * nothing did, so new notifications only showed up in the quick panel.
 *
 * Drawn as an accessibility overlay from [HomeKeyService] (no extra permission),
 * top-right, for 6 s; it never takes focus, so it can't get in the way of the
 * remote. The quick panel still has the full list and the actions.
 */
object HeadsUp {
    private const val TAG = "GhostHeadsUp"
    private const val SHOW_MS = 6000L
    @Volatile var service: AccessibilityService? = null
    private val ui = Handler(Looper.getMainLooper())
    private var current: View? = null
    private val alerted = HashSet<String>()

    /** Should [sbn] (importance [importance]) pop up? */
    fun wanted(sbn: StatusBarNotification, importance: Int, ownPkg: String): Boolean {
        val n = sbn.notification
        if (importance < NotificationManager.IMPORTANCE_DEFAULT) return false
        if (sbn.isOngoing || sbn.packageName == ownPkg || sbn.packageName == "android") return false
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return false
        if (n.flags and Notification.FLAG_FOREGROUND_SERVICE != 0) return false
        if (n.category in setOf(Notification.CATEGORY_TRANSPORT, Notification.CATEGORY_PROGRESS, Notification.CATEGORY_SERVICE)) return false
        if (n.extras.getCharSequence(Notification.EXTRA_TITLE).isNullOrBlank()) return false
        // Updates of something already shown only pop again if the app wants an alert.
        val seen = !alerted.add(sbn.key)
        if (seen && n.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0) return false
        if (alerted.size > 200) alerted.clear()
        return true
    }

    fun forget(key: String) { alerted.remove(key) }

    fun show(sbn: StatusBarNotification) = ui.post {
        val svc = service ?: return@post
        try {
            val wm = svc.getSystemService(WindowManager::class.java)
            hideNow(wm)
            val px = svc.resources.displayMetrics.widthPixels / 1920f   // 1920 grid, like the UI
            fun d(v: Int) = (v * px).toInt()
            val pm = svc.packageManager
            val appName = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)).toString() }.getOrDefault(sbn.packageName)
            val icon = runCatching { pm.getApplicationIcon(sbn.packageName) }.getOrNull()
            val ex = sbn.notification.extras
            val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()

            val card = LinearLayout(svc).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(d(26), d(22), d(30), d(22))
                background = GradientDrawable().apply { cornerRadius = d(22).toFloat(); setColor(Color.parseColor("#F2202124")) }
                elevation = d(12).toFloat()
                addView(ImageView(svc).apply { setImageDrawable(icon); clipToOutline = true
                    outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#33FFFFFF")) }
                }, LinearLayout.LayoutParams(d(72), d(72)))
                addView(LinearLayout(svc).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(d(22), 0, 0, 0)
                    fun tv(s: String, sizePx: Int, color: String, bold: Boolean, lines: Int) = TextView(svc).apply {
                        this.text = s; setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, sizePx * px); setTextColor(Color.parseColor(color))
                        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        maxLines = lines; ellipsize = TextUtils.TruncateAt.END
                    }
                    addView(tv(appName, 20, "#B3FFFFFF", false, 1))
                    addView(tv(title, 28, "#FFFFFFFF", true, 1))
                    if (text.isNotBlank()) addView(tv(text, 22, "#D9FFFFFF", false, 2))
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
            val lp = WindowManager.LayoutParams(d(620), WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT).apply {
                gravity = Gravity.TOP or Gravity.END
                x = d(48); y = d(40)
            }
            card.alpha = 0f; card.translationX = d(80).toFloat()
            wm.addView(card, lp)
            card.animate().alpha(1f).translationX(0f).setDuration(260).start()
            current = card
            ui.postDelayed({ if (current === card) hide() }, SHOW_MS)
        } catch (t: Throwable) { Log.w(TAG, "show failed", t) }
    }

    private var promptView: View? = null
    private var noticeView: View? = null

    /** A self-dismissing info card (e.g. "a plugin update is available"); no key handling. */
    fun notice(title: String, text: String, hint: String, ms: Long = 9000) = ui.post {
        val svc = service ?: return@post
        try {
            val wm = svc.getSystemService(WindowManager::class.java)
            noticeView?.let { runCatching { wm.removeView(it) } }
            val px = svc.resources.displayMetrics.widthPixels / 1920f
            fun d(v: Int) = (v * px).toInt()
            fun tv(s: String, sizePx: Int, color: String, bold: Boolean, lines: Int) = TextView(svc).apply {
                this.text = s; setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, sizePx * px); setTextColor(Color.parseColor(color))
                if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                maxLines = lines; ellipsize = TextUtils.TruncateAt.END
            }
            val card = LinearLayout(svc).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(d(34), d(28), d(34), d(28))
                background = GradientDrawable().apply { cornerRadius = d(24).toFloat(); setColor(Color.parseColor("#F2202124")) }
                elevation = d(12).toFloat()
                addView(tv(title, 30, "#FFFFFFFF", true, 1))
                addView(tv(text, 24, "#D9FFFFFF", false, 3).apply { setPadding(0, d(8), 0, d(14)) })
                addView(tv(hint, 20, "#B3FFFFFF", false, 2))
            }
            val lp = WindowManager.LayoutParams(d(760), WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.END; x = d(48); y = d(40) }
            card.alpha = 0f
            wm.addView(card, lp)
            card.animate().alpha(1f).setDuration(220).start()
            noticeView = card
            ui.postDelayed({
                if (noticeView === card) { noticeView = null; card.animate().alpha(0f).setDuration(200).withEndAction { runCatching { wm.removeView(card) } }.start() }
            }, ms)
        } catch (t: Throwable) { Log.w(TAG, "notice failed", t) }
    }

    /** A card that stays up until [dismissPrompt] (Quick Share asking; keys go to it through HomeKeyService). */
    fun prompt(title: String, text: String, hint: String) = ui.post {
        val svc = service ?: return@post
        try {
            val wm = svc.getSystemService(WindowManager::class.java)
            promptView?.let { runCatching { wm.removeView(it) } }
            val px = svc.resources.displayMetrics.widthPixels / 1920f
            fun d(v: Int) = (v * px).toInt()
            fun tv(s: String, sizePx: Int, color: String, bold: Boolean, lines: Int) = TextView(svc).apply {
                this.text = s; setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, sizePx * px); setTextColor(Color.parseColor(color))
                if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                maxLines = lines; ellipsize = TextUtils.TruncateAt.END
            }
            val card = LinearLayout(svc).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(d(34), d(28), d(34), d(28))
                background = GradientDrawable().apply { cornerRadius = d(24).toFloat(); setColor(Color.parseColor("#F2202124")) }
                elevation = d(12).toFloat()
                addView(tv(title, 30, "#FFFFFFFF", true, 1))
                addView(tv(text, 24, "#D9FFFFFF", false, 3).apply { setPadding(0, d(8), 0, d(14)) })
                addView(tv(hint, 20, "#B3FFFFFF", false, 2))
            }
            val lp = WindowManager.LayoutParams(d(760), WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.END; x = d(48); y = d(40) }
            card.alpha = 0f
            wm.addView(card, lp)
            card.animate().alpha(1f).setDuration(220).start()
            promptView = card
        } catch (t: Throwable) { Log.w(TAG, "prompt failed", t) }
    }

    fun dismissPrompt() = ui.post {
        val v = promptView ?: return@post
        promptView = null
        val wm = service?.getSystemService(WindowManager::class.java) ?: return@post
        runCatching { wm.removeView(v) }
    }

    private fun hide() {
        val v = current ?: return
        val wm = service?.getSystemService(WindowManager::class.java) ?: return
        v.animate().alpha(0f).translationX(v.width * 0.15f).setDuration(220).withEndAction {
            runCatching { wm.removeView(v) }; if (current === v) current = null
        }.start()
    }

    private fun hideNow(wm: WindowManager) {
        val v = current ?: return
        runCatching { wm.removeView(v) }; current = null
    }
}
