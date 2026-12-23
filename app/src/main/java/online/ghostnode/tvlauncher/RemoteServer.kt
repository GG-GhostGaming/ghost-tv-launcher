package online.ghostnode.tvlauncher

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.graphics.asAndroidBitmap
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.Writer
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * The phone companion app ("Ghost Remote", the :remote module) talks to this.
 *
 * Newline-delimited JSON over TCP on the home network, advertised as _ghostremote._tcp.
 * A new phone pairs once with a 4-digit code shown on the TV and then gets a token.
 * Phone → TV: key (remote buttons, via a virtual remote that the shell makes with
 * `uinput`), text / live (typing into the focused field via the accessibility service),
 * clip (the TV's clipboard), media (play, pause, seek... on what plays), open (quick panel...).
 * TV → phone: media (what plays, for the phone's media notification) and input (a text
 * field got focus, so the phone can bring up its keyboard).
 */
object RemoteServer {
    private const val TAG = "GhostRemote"
    const val PORT = 7385
    private const val PREFS = "remote_phones"

    private val ui = Handler(Looper.getMainLooper())
    private val rnd = SecureRandom()
    private lateinit var app: Context
    private var server: ServerSocket? = null
    private var nsd: NsdManager.RegistrationListener? = null
    private val clients = CopyOnWriteArrayList<Client>()

    fun phones(ctx: Context): Map<String, String> {
        val o = JSONObject(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("tokens", "{}")!!)
        return o.keys().asSequence().associateWith { o.getString(it) }
    }
    fun forgetPhones(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("tokens", "{}").apply()
        for (c in clients) c.close()
        Log.i(TAG, "forgot all phone remotes")
    }
    @Synchronized private fun addPhone(token: String, name: String) {
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val o = JSONObject(p.getString("tokens", "{}")!!); o.put(token, name)
        p.edit().putString("tokens", o.toString()).apply()
    }

    @Synchronized fun start(ctx: Context) {
        app = ctx.applicationContext
        if (server != null) return
        val ss = runCatching { ServerSocket(PORT) }.recoverCatching { ServerSocket(0) }.getOrElse { Log.w(TAG, "listen", it); return }
        server = ss
        thread(name = "remote-accept", isDaemon = true) {
            while (!ss.isClosed) {
                val s = runCatching { ss.accept() }.getOrNull() ?: break
                thread(name = "remote-conn", isDaemon = true) { Client(s).run() }
            }
        }
        val info = NsdServiceInfo().apply { serviceName = QuickShare.name(app); serviceType = "_ghostremote._tcp"; port = ss.localPort }
        nsd = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) { Log.i(TAG, "advertised as ${i.serviceName}") }
            override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) { Log.w(TAG, "advert failed $e") }
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
        }
        runCatching { app.getSystemService(NsdManager::class.java).registerService(info, NsdManager.PROTOCOL_DNS_SD, nsd) }
        Log.i(TAG, "phone remote server on port ${ss.localPort}")
        thread(name = "remote-media", isDaemon = true) { mediaLoop() }
    }

    // ---- One phone ----------------------------------------------------------------------

    private class Client(val s: Socket) {
        val out: Writer = s.getOutputStream().bufferedWriter()
        var authed = false
        var name = "Phone"
        var code: String? = null
        @Volatile var lastMedia = ""

        fun send(o: JSONObject) = runCatching { synchronized(out) { out.write(o.toString()); out.write("\n"); out.flush() } }.isSuccess
        fun close() { runCatching { s.close() } }

        fun run() {
            clients += this
            try {
                s.tcpNoDelay = true
                val r = BufferedReader(InputStreamReader(s.getInputStream()))
                while (true) {
                    val line = r.readLine() ?: break
                    val m = runCatching { JSONObject(line) }.getOrNull() ?: continue
                    runCatching { handle(m) }.onFailure { Log.w(TAG, "message ${m.optString("t")}", it) }
                }
            } catch (_: Exception) {
            } finally {
                clients -= this; close(); countPhones()
                if (code != null) HeadsUp.dismissPrompt()
                Typing.endLive(false)
                Log.i(TAG, "$name disconnected")
            }
        }

        fun handle(m: JSONObject) {
            val t = m.optString("t")
            if (!authed) {
                when (t) {
                    "hello" -> {
                        name = m.optString("name", "Phone").take(40)
                        val tok = m.optString("token", "")
                        if (tok.isNotEmpty() && phones(app).containsKey(tok)) welcome(null)
                        else {
                            code = String.format("%04d", rnd.nextInt(10000))
                            HeadsUp.prompt("Phone remote: $name", "Enter this code on your phone to pair it", "Code  $code")
                            send(JSONObject().put("t", "pair"))
                            Log.i(TAG, "$name pairing")
                        }
                    }
                    "code" -> {
                        if (code != null && m.optString("code") == code) {
                            val tok = ByteArray(24).also { rnd.nextBytes(it) }.joinToString("") { "%02x".format(it) }
                            addPhone(tok, name); HeadsUp.dismissPrompt(); code = null; welcome(tok)
                        } else send(JSONObject().put("t", "badcode"))
                    }
                }
                return
            }
            when (t) {
                "key" -> VirtualKeys.press(m.optString("k"), m.optBoolean("long", false))
                "text" -> Typing.append(m.optString("text"), m.optBoolean("enter", false))
                "live" -> Typing.live(m.optString("text"))
                "livedone" -> Typing.endLive(m.optBoolean("enter", false))
                "clip" -> setClip(m.optString("text"), name)
                "media" -> media(m.optString("a"), m.optLong("pos", -1))
                "open" -> ui.post {
                    when (m.optString("what")) {
                        "quickpanel", "switcher" ->   // like the gear on the TV's own remote: the levels while the volume bar is up
                            if (!VolumePanel.expand()) online.ghostnode.tvlauncher.core.Open.quickPanel()
                        "settings" -> online.ghostnode.tvlauncher.core.Open.settings()
                        "home" -> online.ghostnode.tvlauncher.core.Open.home()
                        "inputs" -> SystemActions.openInputs(app)
                        "voice" -> SystemActions.openGemini(app)
                        // The remote's TV button, with whatever it's set to do.
                        "tv" -> Remaps.perform(app, Remaps(app).get(HomeKeyService.KEY_TV) ?: "sys:multiview")
                    }
                }
                // Ghost TV's colours, for a remote that follows them.
                "look" -> Prefs(app).let { p -> send(JSONObject().put("t", "look").put("accent", p.accent).put("highlight", p.highlight).put("glow", p.glowColor).put("bg", p.bgStyle)) }
                // The apps on Home (its order, hidden ones left out), their pictures, and opening one.
                "apps" -> thread(isDaemon = true) { runCatching {
                    val list = org.json.JSONArray()
                    for (a in homeApps()) list.put(JSONObject().put("p", a.pkg).put("n", a.label)
                        .put("v", runCatching { app.packageManager.getPackageInfo(a.pkg, 0).lastUpdateTime }.getOrDefault(0L)))
                    send(JSONObject().put("t", "apps").put("list", list))
                }.onFailure { Log.w(TAG, "apps", it) } }
                "icons" -> m.optJSONArray("p")?.let { want -> thread(isDaemon = true) { runCatching {
                    val pkgs = (0 until want.length()).map { want.getString(it) }.toSet()
                    for (a in homeApps()) if (a.pkg in pkgs) {
                        val o = java.io.ByteArrayOutputStream()
                        (a.banner ?: a.icon).asAndroidBitmap().compress(Bitmap.CompressFormat.WEBP_LOSSY, 85, o)
                        if (!send(JSONObject().put("t", "icon").put("p", a.pkg).put("img", Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP)))) break
                    }
                }.onFailure { Log.w(TAG, "icons", it) } } }
                "launch" -> m.optString("p").let { pkg -> thread(isDaemon = true) {
                    if (homeApps().any { it.pkg == pkg }) {
                        online.ghostnode.tvlauncher.core.Power.wakeAndWait()
                        val ok = online.ghostnode.tvlauncher.core.Open.app(pkg)
                        Log.i(TAG, "$name opened $pkg: $ok")
                    }
                } }
                // Spoken on the phone, asked on the TV.
                "ask" -> m.optString("text").take(500).let { q -> if (q.isNotBlank()) ui.post { SystemActions.askGemini(app, q) } }
                "ping" -> send(JSONObject().put("t", "pong"))
            }
        }

        fun welcome(token: String?) {
            authed = true
            countPhones()
            send(JSONObject().put("t", "ok").put("tv", QuickShare.name(app)).apply { if (token != null) put("token", token) })
            lastMedia = ""
            VirtualKeys.warm()   // the virtual remote ready before the first press
            Log.i(TAG, "$name connected")
        }
    }

    private fun homeApps() = synchronized(Apps) { Apps.ordered(Apps.load(app), Prefs(app)) }

    // ---- Clipboard ------------------------------------------------------------------------

    fun setClip(text: String, from: String) = ui.post {
        if (text.isEmpty()) return@post
        app.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("From $from", text))
        online.ghostnode.tvlauncher.core.Notify.toast("Copied from $from")
        Log.i(TAG, "clipboard from $from (${text.length} chars)")
    }

    // ---- Media ------------------------------------------------------------------------------

    private fun media(a: String, pos: Long) = with(online.ghostnode.tvlauncher.core.Media) {
        when (a) {
            "play" -> play(); "pause" -> pause(); "toggle" -> toggle()
            "next" -> next(); "prev" -> previous()
            "ff" -> seekBy(30_000); "rew" -> seekBy(-10_000)
            "seek" -> if (pos >= 0) seekTo(pos)
            "stop" -> stop()
        }
    }

    private fun countPhones() = online.ghostnode.tvlauncher.core.Events.phones.set(clients.count { it.authed })

    private fun mediaLoop() {
        var artFor = ""
        var art: String? = null
        var artTries = 0
        var tick = 0
        while (true) {
            // Asleep until a phone is connected (no polling while nobody listens).
            online.ghostnode.tvlauncher.core.Events.phones.await { it > 0 }
            Thread.sleep(1000); tick++
            val authed = clients.filter { it.authed }
            if (authed.isEmpty()) continue
            val p = runCatching { currentMedia(app) }.getOrNull()
            val msg = JSONObject().put("t", "media")
            val key: String
            if (p == null) { key = "none"; msg.put("none", true) }
            else {
                // Its picture: often there a moment after the title, or only as an address. Tried
                // until there is one (each episode has its own, whatever the title).
                val what = p.artUri ?: "${p.title}|${p.sub}"
                if (what != artFor) { artFor = what; art = null; artTries = 0 }
                if (art == null && artTries < 10) {
                    artTries++
                    art = runCatching { (p.art?.asAndroidBitmap() ?: p.artUri?.let { artFrom(it) })?.let { thumb(it) } }
                        .onFailure { Log.w(TAG, "picture: ${it.message}") }.getOrNull()
                    if (art != null) Log.i(TAG, "picture ready after $artTries (${art!!.length / 1024} KB)")
                }
                key = "${p.title}|${p.sub}|${p.playing}|${p.dur}|${p.pos / 15000}|${art?.hashCode()}"
                msg.put("title", p.title).put("sub", p.sub ?: "").put("playing", p.playing)
                    .put("pos", p.pos).put("dur", p.dur).put("app", p.c.packageName)
                if (art != null) msg.put("art", art)
            }
            for (c in authed) if (c.lastMedia != key || tick % 10 == 0) { c.lastMedia = key; c.send(msg) }
        }
    }

    /** The picture at an address the player gave (your server, YouTube, or another app's file). */
    private fun artFrom(uri: String): Bitmap? {
        val bytes = if (uri.startsWith("http")) {
            val c = java.net.URL(uri).openConnection() as java.net.HttpURLConnection
            c.connectTimeout = 2000; c.readTimeout = 3000
            try { c.inputStream.use { it.readBytes() } } finally { c.disconnect() }
        } else app.contentResolver.openInputStream(android.net.Uri.parse(uri))?.use { it.readBytes() } ?: return null
        return android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }

    private fun thumb(b0: Bitmap): String {
        // (A picture in video memory can't be scaled or saved as it is.)
        val b = if (b0.config == Bitmap.Config.HARDWARE) b0.copy(Bitmap.Config.ARGB_8888, false) else b0
        val s = 320f / maxOf(b.width, b.height)
        val sb = if (s < 1f) Bitmap.createScaledBitmap(b, (b.width * s).toInt().coerceAtLeast(1), (b.height * s).toInt().coerceAtLeast(1), true) else b
        val o = java.io.ByteArrayOutputStream(); sb.compress(Bitmap.CompressFormat.JPEG, 80, o)
        return Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP)
    }

    // ---- A TV text field got focus: the phone can open its keyboard -------------------------

    fun inputFocused(text: String) {
        val msg = JSONObject().put("t", "input").put("text", text)
        for (c in clients) if (c.authed) c.send(msg)
    }
}

/**
 * Remote buttons from the phone, pressed on a virtual remote: the shell's `uinput` tool
 * (over Shizuku) makes a USB remote with arrows, OK, Back, Home... and keeps reading key
 * presses from us. To Android (and to Ghost TV's own key handling) they are a real remote's
 * presses, fast enough to hold an arrow. No letter keys, so the TV doesn't think a keyboard
 * is plugged in and hide its on-screen keyboard. Falls back to `input keyevent`.
 */
object VirtualKeys {
    private const val TAG = "GhostRemote"
    // name -> (Linux key code for uinput, Android key code for the fallback)
    private val keys = mapOf(
        "up" to (103 to 19), "down" to (108 to 20), "left" to (105 to 21), "right" to (106 to 22),
        "ok" to (353 to 23), "back" to (158 to 4), "home" to (172 to 3), "menu" to (139 to 82),
        "volup" to (115 to 24), "voldown" to (114 to 25), "mute" to (113 to 164), "power" to (116 to 26),
        "playpause" to (164 to 85), "next" to (163 to 87), "prev" to (165 to 88), "ff" to (208 to 90), "rew" to (168 to 89),
        "del" to (14 to 67), "enter" to (28 to 66),
        "chup" to (402 to 166), "chdown" to (403 to 167), "guide" to (362 to 172),
        "red" to (398 to 183), "green" to (399 to 184), "yellow" to (400 to 185), "blue" to (401 to 186),
        "info" to (0 to 165),   // 0: the TV's key map has no such button, so it's sent by the shell
    ) + (0..9).associate { "n$it" to ((if (it == 0) 11 else it + 1) to 7 + it) }
    private var proc: Process? = null
    private var w: Writer? = null

    @Synchronized private fun ensure(): Writer? {
        val p = proc
        if (p != null && w != null && runCatching { p.exitValue(); false }.getOrDefault(true)) return w
        proc = null; w = null
        if (!ShizukuShell.isRunning() || !ShizukuShell.hasPermission()) return null
        return runCatching {
            val m = rikka.shizuku.Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
            m.isAccessible = true
            val np = m.invoke(null, arrayOf("uinput", "-"), null, null) as Process
            thread(isDaemon = true) { runCatching { np.inputStream.copyTo(java.io.OutputStream.nullOutputStream()) } }
            thread(isDaemon = true) { runCatching { np.errorStream.bufferedReader().forEachLine { Log.w(TAG, "uinput: $it") } } }
            val wr = np.outputStream.bufferedWriter()
            val codes = keys.values.filter { it.first > 0 }.joinToString(",") { it.first.toString() }
            wr.write("""{"id":1,"command":"register","name":"Ghost Remote (phone)","vid":18263,"pid":20530,"bus":"usb","configuration":[{"type":100,"data":[1]},{"type":101,"data":[$codes]}]}""" + "\n")
            wr.flush()
            Thread.sleep(1200)   // Android adding the device: presses before that are dropped
            proc = np; w = wr
            Log.i(TAG, "virtual remote up")
            wr
        }.onFailure { Log.w(TAG, "virtual remote", it) }.getOrNull()
    }

    fun warm() { thread(isDaemon = true) { synchronized(this) { ensure() } } }

    fun press(name: String, long: Boolean = false) {
        val k = keys[name] ?: return
        thread(isDaemon = true) {
            synchronized(this) {
                if (k.first == 0) { runCatching { ShizukuShell.exec("input keyevent ${k.second}") }; return@thread }
                val wr = ensure()
                val ok = wr != null && runCatching {
                    val hold = if (long) 900 else 40
                    wr.write("""{"id":1,"command":"inject","events":[1,${k.first},1,0,0,0]}""" + "\n")
                    wr.write("""{"id":1,"command":"delay","duration":$hold}""" + "\n")
                    wr.write("""{"id":1,"command":"inject","events":[1,${k.first},0,0,0,0]}""" + "\n")
                    wr.flush()
                }.isSuccess
                if (!ok) { proc = null; w = null; runCatching { ShizukuShell.exec("input keyevent ${if (long) "--longpress " else ""}${k.second}") } }
            }
        }
    }
}

/** Typing from the phone into the TV's focused text field (accessibility), or `input text`. */
object Typing {
    private var liveBase: String? = null
    private var liveShell: String? = null   // live typing without a field we can set: what we typed so far

    private fun field(): AccessibilityNodeInfo? =
        HomeKeyService.me?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }

    private fun current(n: AccessibilityNodeInfo) = if (n.isShowingHintText) "" else n.text?.toString() ?: ""

    private fun set(n: AccessibilityNodeInfo, s: String): Boolean {
        val ok = n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, s) })
        if (ok) n.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, s.length)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, s.length)
        })
        return ok
    }

    private fun shellText(t: String) {
        if (t.isEmpty()) return
        val arg = t.replace("%", "\\%").replace(" ", "%s").replace("'", "'\\''")
        runCatching { ShizukuShell.exec("input text '$arg'") }
    }

    @Synchronized fun append(text: String, enter: Boolean) {
        val n = field()
        if (n == null || !set(n, current(n) + text)) shellText(text)
        if (enter) { Thread.sleep(80); VirtualKeys.press("enter") }
    }

    @Synchronized fun live(text: String) {
        val n = field()
        if (n != null && liveShell == null) {
            val base = liveBase ?: current(n).also { liveBase = it }
            if (set(n, base + text)) return
        }
        // No field to set: send the difference as keys.
        val was = liveShell ?: ""
        var same = 0
        while (same < was.length && same < text.length && was[same] == text[same]) same++
        repeat(was.length - same) { VirtualKeys.press("del") }
        shellText(text.substring(same))
        liveShell = text
    }

    @Synchronized fun endLive(enter: Boolean) {
        liveBase = null; liveShell = null
        if (enter) VirtualKeys.press("enter")
    }
}
