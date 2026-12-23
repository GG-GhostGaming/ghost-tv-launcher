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
 * A small "Claude is using the TV" badge in the top-right corner, up just while Claude
 * presses buttons on the TV over adb, so you know not to use the remote for a moment.
 * It chimes when it appears.
 *
 *   adb shell am broadcast -a online.ghostnode.tvlauncher.AGENT --ez on true [--ei secs N]
 *       show (or keep showing) for N more seconds (default 8); send it again before each step
 *   adb shell am broadcast -a online.ghostnode.tvlauncher.AGENT --ez on false   hide now
 *
 * Only the adb shell can send it (DUMP permission), not other apps. With no new "on" it
 * goes away by itself after those few seconds, so it's never left up while nothing happens.
 */
object AgentBadge {
    const val ACTION = "online.ghostnode.tvlauncher.AGENT"
    private const val DEFAULT_SECS = 8
    private val main = Handler(Looper.getMainLooper())
    private var view: View? = null
    private var pulse: ObjectAnimator? = null
    private val autoHide = Runnable { hide() }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.getBooleanExtra("on", true)) show(i.getIntExtra("secs", DEFAULT_SECS).coerceIn(2, 120)) else hide()
            // Test hooks for Claude's on-TV checks (same adb-only broadcast):
            //   --es open quickpanel|switcher   open an overlay as the remote would
            //   --es play <file url>            play a local test clip; nothing is reported to Jellyfin
            when (i.getStringExtra("open")) {
                "quickpanel" -> QuickPanelActivity.open(c)
                "switcher" -> AppSwitcherActivity.open(c)
                "multiview" -> MultiViewActivity.open(c)
                "music" -> MusicBrowseActivity.start(c, i.getStringExtra("tab"), i.getStringExtra("page"))
                "musicplayer" -> MusicPlayerActivity.start(c)
            }
            //   --es ring layer|window|old|still|<step, 0.03>   how the focus ring breathes (to compare the cost)
            i.getStringExtra("ring")?.let { online.ghostnode.tvlauncher.ui.RingLayer.mode = it; it.toFloatOrNull()?.let { s -> online.ghostnode.tvlauncher.ui.RingLayer.step = s; online.ghostnode.tvlauncher.ui.RingLayer.mode = "layer" }; Log.i("GhostAgent", "ring $it") }
            //   --es probe <mode> --ei probesecs N   hidden test screen (ProbeActivity)
            i.getStringExtra("probe")?.let { m ->
                c.startActivity(Intent(c, ProbeActivity::class.java).putExtra("mode", m)
                    .putExtra("secs", i.getIntExtra("probesecs", 25)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            //   --es qstiles show|restore       log the quick panel's tiles / put back the set it had on
            //                                   7 Dec 2026 (+ every smart home device allowed on the panel)
            //   --es mvsize <pkg>=<pct>         a Multiview phone app's size (0 auto, 100, 85, 70, 55)
            i.getStringExtra("mvsize")?.let { v ->
                val pkg = v.substringBefore('='); val pct = v.substringAfter('=').toIntOrNull() ?: 0
                Prefs(c).setMvSize(pkg, pct); Log.i("GhostAgent", "mvsize $pkg = ${Prefs(c).mvSize(pkg)} (apps ${Prefs(c).mvApps})")
            }
            //   --ez focusprobe true|false      log focus moves inside apps (tag GhostFocus)
            //   --es tap x,y                    tap the screen there (accessibility gesture)
            //   --es bgopen <pkg> --es bounds l,t,r,b [--ez behind true]   open an app as a window
            // (adb test hook: install the newest YouTube plugin now, as Settings' "Install update" does.)
            if (i.getBooleanExtra("ytplugin_update", false)) {
                val app = c.applicationContext
                kotlin.concurrent.thread { Log.i("GhostAgent", "ytplugin: ${YouTubePlugin.check(app, install = true)}") }
            }
            // (adb test hook: answer a Quick Share prompt as the remote would: 0 decline, 1 just once,
            // 2 allow this phone. adb-injected keys skip the accessibility key filter, so they can't.)
            if (i.hasExtra("qs_answer")) Log.i("GhostAgent", "qs_answer ${i.getIntExtra("qs_answer", 0)}: ${QuickShare.answerPrompt(i.getIntExtra("qs_answer", 0))}")
            // (adb test hook: the allowed-phones log, and revoking one.)
            if (i.getBooleanExtra("qs_devices", false)) Log.i("GhostAgent", "qs_devices " + QuickShare.devices(c).joinToString { "${it.name} first=${it.first} last=${it.last} count=${it.count}" })
            i.getStringExtra("qs_revoke")?.let { QuickShare.revoke(c, it); Log.i("GhostAgent", "qs_revoke $it") }
            // (adb test hook: play a YouTube video in Ghost TV's player, e.g. a 4K upright Short.)
            i.getStringExtra("ytplay")?.let { id -> Log.i("GhostAgent", "ytplay $id"); PlayerActivity.startYouTube(c.applicationContext, id) }
            // (adb test hook: upright 4K on its side on the hardware decoder, 1 on (default) / 0 off, until restart.)
            if (i.hasExtra("rotated_hw_mode")) {
                FreshCodecRenderers.enabled = i.getIntExtra("rotated_hw_mode", 1) > 0
                FreshCodecRenderers.rotatedHw = FreshCodecRenderers.enabled
                Log.i("GhostAgent", "rotated_hw ${FreshCodecRenderers.enabled}")
            }
            if (i.hasExtra("upright_compress_off")) {
                FreshCodecRenderers.compressOff = i.getIntExtra("upright_compress_off", 1) > 0
                Log.i("GhostAgent", "upright compress off ${FreshCodecRenderers.compressOff}")
            }
            // (adb test hook: play the sleep or wake animation without sleeping.)
            i.getStringExtra("powertest")?.let { PowerAnim.test(it) }
            //   --es remote phones|forget   paired phone remotes
            //   --es qsrevoke <phone name>             remove one allowed Quick Share phone (tests)
            i.getStringExtra("qsrevoke")?.let { QuickShare.revoke(c, it); Log.i("GhostAgent", "allowed phones: " + QuickShare.trusted(c)) }
            //   --es events dump                      every hub signal, its value and who watches it
            i.getStringExtra("events")?.let { Log.i("GhostAgent", "events:\n" + online.ghostnode.tvlauncher.core.Events.dump()) }
            i.getStringExtra("remote")?.let { k -> if (k == "forget") RemoteServer.forgetPhones(c); Log.i("GhostAgent", "remote phones: " + RemoteServer.phones(c).values) }
            //   --es powerkey apply|release|status   the remote's power button through Ghost TV
            i.getStringExtra("powerkey")?.let { k ->
                when (k) { "apply" -> PowerKey.apply(c); "release" -> PowerKey.release(c) }
                Log.i("GhostAgent", "powerkey $k: " + PowerKey.status(c))
            }
            // (adb test hook: show the plugin-update card.)
            if (i.getBooleanExtra("ytnotice", false))
                HeadsUp.notice("Plugin update available", "YouTube plugin\n32.99s (3)  →  33.10s (4)", "Settings › YouTube to update, or turn on auto-update")
            if (i.hasExtra("focusprobe")) { HomeKeyService.focusProbe = i.getBooleanExtra("focusprobe", false); Log.i("GhostAgent", "focusprobe ${HomeKeyService.focusProbe}") }
            i.getStringExtra("tap")?.let { v ->
                val (x, y) = v.split(',').map { it.trim().toFloat() }
                Log.i("GhostAgent", "tap $x,$y sent=${HomeKeyService.me?.tap(x, y)}")
            }
            i.getStringExtra("bgopen")?.let { pkg ->
                val b = (i.getStringExtra("bounds") ?: "0,0,960,540").split(',').map { it.trim().toInt() }
                val launch = c.packageManager.getLaunchIntentForPackage(pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val opts = android.app.ActivityOptions.makeBasic().setLaunchBounds(android.graphics.Rect(b[0], b[1], b[2], b[3])).toBundle().apply {
                    putInt("android.activity.windowingMode", 5)
                    if (i.getBooleanExtra("behind", false)) putBoolean("android.activity.avoidMoveToFront", true)
                }
                val r = runCatching { c.startActivity(launch, opts) }
                Log.i("GhostAgent", "bgopen $pkg $b behind=${i.getBooleanExtra("behind", false)} -> ${r.exceptionOrNull() ?: "ok"}")
            }
            i.getStringExtra("qstiles")?.let { m ->
                val prefs = Prefs(c)
                if (m == "restore") {
                    val base = listOf("screensaver", "inputs", "multiview", "picture", "sound", "network", "smarthome",
                        "bluetooth", "accessibility", "sleep", "power")
                    val ha = prefs.haShown.keys.filter { prefs.haOnPanel(it) }.map { "ha:$it" }
                    val keptHa = prefs.qsTiles.filter { it.startsWith("ha:") }
                    prefs.qsTiles = base + (keptHa + ha).distinct()
                }
                android.util.Log.i("GhostAgent", "quick panel tiles: ${prefs.qsTiles.joinToString(",")}")
            }
            //   --ei holdok <ms>                hold OK that long, as the remote does (down, repeats every
            //                                   50 ms, up), into Ghost TV's own focused window
            if (i.hasExtra("holdok")) {
                val ms = i.getIntExtra("holdok", 2000).coerceIn(100, 10_000)
                Thread {
                    runCatching {
                        val inst = android.app.Instrumentation()
                        val t0 = android.os.SystemClock.uptimeMillis()
                        fun ev(action: Int, rep: Int) = android.view.KeyEvent(t0, android.os.SystemClock.uptimeMillis(), action,
                            android.view.KeyEvent.KEYCODE_DPAD_CENTER, rep, 0, android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
                            if (rep == 1) android.view.KeyEvent.FLAG_LONG_PRESS else 0, android.view.InputDevice.SOURCE_DPAD)
                        inst.sendKeySync(ev(android.view.KeyEvent.ACTION_DOWN, 0))
                        Thread.sleep(400)
                        var rep = 1
                        while (android.os.SystemClock.uptimeMillis() - t0 < ms) { inst.sendKeySync(ev(android.view.KeyEvent.ACTION_DOWN, rep++)); Thread.sleep(50) }
                        inst.sendKeySync(ev(android.view.KeyEvent.ACTION_UP, 0))
                        android.util.Log.i("GhostAgent", "held OK $ms ms ($rep repeats)")
                    }.onFailure { android.util.Log.w("GhostAgent", "holdok", it) }
                }.start()
            }
            //   --es paneplay <file url>        the same, in the Multiview Home pane you're in
            i.getStringExtra("paneplay")?.let { u -> PanePlay.handler?.invoke(PanePlay.Req("test", 0, u)) }
            // Test clip full screen, straight into picture in picture over an HDMI input (--es pipinput <id>).
            i.getStringExtra("pipplay")?.let { u ->
                PlayerActivity.stopAll()
                c.startActivity(Intent(c, PlayerActivity::class.java).putExtra("test_url", u).putExtra("id", "test")
                    .putExtra("pip", i.getStringExtra("pipinput") ?: "").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK))
            }
            // Plugin: install the newest now; "ytraw" = url|json body through the plugin's signed client.
            if (i.hasExtra("ytplugin_update")) Thread { Log.i("GhostAgent", "ytplugin_update: ${YouTubePlugin.check(c.applicationContext, install = true)}") }.start()
            i.getStringExtra("ytraw")?.let { v -> Thread {
                val r = YouTubePlugin.raw(c.applicationContext, v.substringBefore('|'), v.substringAfter('|', "{}"))
                val b = r.optString("body")
                Log.i("GhostAgent", "ytraw ${r.optInt("code")} ${r.optString("error")} len=${b.length}")
                runCatching { java.io.File(c.getExternalFilesDir(null), "ytraw.json").writeText(b) }
            }.start() }
            i.getStringExtra("play")?.let { u ->
                c.startActivity(Intent(c, PlayerActivity::class.java).putExtra("test_url", u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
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

    fun show(secs: Int = DEFAULT_SECS) { main.post {
        main.removeCallbacks(autoHide); main.postDelayed(autoHide, secs * 1000L)
        if (view != null) return@post
        // Once per stretch of work, not each time the badge comes back.
        val now = android.os.SystemClock.elapsedRealtime()
        if (chimedAt == 0L || now - chimedAt > 15 * 60_000L) chime()
        chimedAt = now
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
            // No blinking: a steady badge doesn't redraw every frame (it would load the TV
            // while it's being tested for smoothness).
            Log.i("GhostAgent", "badge on")
        } catch (t: Throwable) { Log.w("GhostAgent", "badge failed", t) }
    } }

    /** A soft two-note chime (synthesised, so it doesn't depend on the TV's sound files). */
    private var chimedAt = 0L
    internal fun chime() = kotlin.concurrent.thread {
        runCatching {
            val rate = 44100
            val notes = listOf(1046.5 to 0.16, 1568.0 to 0.34)   // C6 then G6
            val total = notes.sumOf { (it.second * rate).toInt() }
            val pcm = ShortArray(total); var o = 0
            notes.forEach { (f, d) ->
                val n = (d * rate).toInt()
                for (k in 0 until n) {
                    val t = k.toDouble() / rate
                    val env = Math.min(1.0, k / (0.005 * rate)) * Math.exp(-t * 7)
                    pcm[o + k] = (Math.sin(2 * Math.PI * f * t) * env * 0.05 * Short.MAX_VALUE).toInt().toShort()
                }
                o += n
            }
            val track = android.media.AudioTrack.Builder()
                .setAudioAttributes(android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(android.media.AudioFormat.Builder().setSampleRate(rate)
                    .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(android.media.AudioTrack.MODE_STATIC).setBufferSizeInBytes(total * 2).build()
            track.write(pcm, 0, total); track.play()
            Thread.sleep(700); track.release()
        }.onFailure { Log.w("GhostAgent", "chime", it) }
    }

    /** Puts the badge back on top (another overlay, like [LaunchCover], went over it). */
    fun raise() { main.post {
        val v = view ?: return@post
        val wm = HeadsUp.service?.getSystemService(WindowManager::class.java) ?: return@post
        runCatching { val lp = v.layoutParams; wm.removeView(v); wm.addView(v, lp) }
            .onFailure { Log.w("GhostAgent", "raise", it) }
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
