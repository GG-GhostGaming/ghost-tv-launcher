package online.ghostnode.tvremote

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.Writer
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/** What the TV is playing, as it reports it. */
data class Media(val title: String, val sub: String, val playing: Boolean, val pos: Long, val dur: Long,
                 val at: Long, val art: Bitmap?, val app: String)

/** An app on the TV; [version] changes when it's updated (its picture may have too). */
data class TvApp(val pkg: String, val name: String, val version: Long)

sealed class Status {
    data object Off : Status()
    data object Searching : Status()
    data class Connecting(val host: String) : Status()
    data object NeedCode : Status()
    data object BadCode : Status()
    data class Connected(val tv: String) : Status()
}

/**
 * The connection to Ghost TV's RemoteServer: newline JSON over TCP on the home network,
 * found with mDNS (_ghostremote._tcp) or a typed address. Paired once with the code the
 * TV shows; the token is kept. Reconnects while anyone [hold]s it (the screen, the service).
 */
object TvLink {
    private const val TAG = "GhostRemote"
    private const val PREFS = "tvlink"

    val status = MutableStateFlow<Status>(Status.Off)
    val media = MutableStateFlow<Media?>(null)
    /** The TV focused a text field (its current text). */
    val input = MutableSharedFlow<String>(extraBufferCapacity = 4)

    /** The TV's apps, and their pictures by package. Kept, so they're there before it connects. */
    val apps = MutableStateFlow<List<TvApp>>(emptyList())
    val icons = androidx.compose.runtime.mutableStateMapOf<String, Bitmap>()

    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val holders = HashSet<String>()
    private var sock: Socket? = null
    private var out: Writer? = null
    private var worker: Thread? = null
    private var lastArt: Bitmap? = null
    private var lastArt64 = ""
    /** When the TV last said anything. */
    @Volatile private var heardAt = 0L
    /** Cuts a wait short: the network came back, or you opened the app. */
    private val nudge = java.util.concurrent.Semaphore(0)
    private fun rest(ms: Long) { nudge.drainPermits(); nudge.tryAcquire(ms, java.util.concurrent.TimeUnit.MILLISECONDS) }

    private fun prefs() = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    var manualHost: String
        get() = prefs().getString("manual", "")!!
        set(v) { prefs().edit().putString("manual", v.trim()).apply(); reconnect() }
    /** Where the TV is (or was last). */
    val host: String? get() = manualHost.substringBefore(':').ifBlank { prefs().getString("last", null)?.substringBeforeLast(':') }
    var background: Boolean
        get() = prefs().getBoolean("background", true)
        set(v) = prefs().edit().putBoolean("background", v).apply()

    fun init(ctx: Context) {
        if (::app.isInitialized) return
        app = ctx.applicationContext
        // Wi-Fi back (or another one): look again now, not at the next try.
        runCatching {
            app.getSystemService(android.net.ConnectivityManager::class.java).registerNetworkCallback(
                android.net.NetworkRequest.Builder().addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI).build(),
                object : android.net.ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(n: android.net.Network) = check()
                    override fun onLost(n: android.net.Network) = check()
                })
        }
        thread(isDaemon = true) { prefs().getString("apps", null)?.let { s -> runCatching { gotApps(org.json.JSONArray(s), ask = false) } } }
    }

    // ---- The TV's apps ----
    private fun pic(a: TvApp) = java.io.File(java.io.File(app.filesDir, "apps").apply { mkdirs() }, "${a.pkg}-${a.version}")

    @Synchronized private fun gotApps(l: org.json.JSONArray, ask: Boolean) {
        val list = (0 until l.length()).map { l.getJSONObject(it) }.map { TvApp(it.getString("p"), it.getString("n"), it.optLong("v")) }
            .filter { it.pkg.matches(Regex("[A-Za-z0-9_.]+")) }
        if (!ask && apps.value.isNotEmpty()) return   // the TV's own answer came first
        if (ask) {
            prefs().edit().putString("apps", l.toString()).apply()
            val keep = list.map { pic(it).name }.toSet()
            java.io.File(app.filesDir, "apps").listFiles()?.forEach { if (it.name !in keep) it.delete() }
        }
        val missing = org.json.JSONArray()
        for (a in list) {
            val b = pic(a).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }
            if (b != null) icons[a.pkg] = b else missing.put(a.pkg)
        }
        apps.value = list
        if (ask && missing.length() > 0) send(JSONObject().put("t", "icons").put("p", missing))
    }

    private fun gotIcon(m: JSONObject) {
        val a = apps.value.firstOrNull { it.pkg == m.optString("p") } ?: return
        val bytes = Base64.decode(m.getString("img"), Base64.DEFAULT)
        val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return
        pic(a).writeBytes(bytes); icons[a.pkg] = b
    }

    @Synchronized fun hold(ctx: Context, who: String) {
        init(ctx); holders += who
        if (worker == null) { worker = thread(name = "tvlink", isDaemon = true) { loop() } }
        else check()
    }

    /** Still there? A connection that died while the phone slept looks fine until it's asked: no answer in 3 s = a new one. */
    private fun check() {
        nudge.release()
        val s = sock?.takeIf { status.value is Status.Connected } ?: return
        val asked = android.os.SystemClock.elapsedRealtime()
        send(JSONObject().put("t", "ping"))
        main.postDelayed({ if (sock === s && heardAt < asked) thread { Log.i(TAG, "no answer: connecting again"); runCatching { s.close() } } }, 3000)
    }

    @Synchronized fun release(who: String) {
        holders -= who
        if (holders.isEmpty()) { runCatching { sock?.close() } }
    }

    private fun wanted() = synchronized(this) { holders.isNotEmpty() }

    fun reconnect() { runCatching { sock?.close() } }

    private fun deviceName(): String =
        runCatching { Settings.Global.getString(app.contentResolver, "device_name") }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: "${Build.MANUFACTURER} ${Build.MODEL}"

    private fun loop() {
        while (true) {
            if (!wanted()) {
                status.value = Status.Off; media.value = null
                synchronized(this) { if (holders.isEmpty()) { worker = null; return } }
            }
            val target = manualHost.takeIf { it.isNotBlank() }?.let { h ->
                val parts = h.split(":"); parts[0] to (parts.getOrNull(1)?.toIntOrNull() ?: 7385)
            } ?: lastPlace() ?: discover()
            if (target == null) { rest(1000); continue }
            status.value = Status.Connecting(target.first)
            runCatching { session(target.first, target.second) }.onFailure { Log.i(TAG, "link: ${it.message}") }
            sock = null; out = null
            if (status.value !is Status.NeedCode && status.value !is Status.BadCode) status.value = Status.Searching
            media.value = null
            if (wanted()) rest(1500)
        }
    }

    /** Where the TV was last time, if it's there now: no search needed. */
    private fun lastPlace(): Pair<String, Int>? {
        val last = prefs().getString("last", null) ?: return null
        val host = last.substringBeforeLast(':'); val port = last.substringAfterLast(':').toIntOrNull() ?: return null
        status.value = Status.Searching
        return if (runCatching { Socket().use { it.connect(InetSocketAddress(host, port), 1500) } }.isSuccess) host to port else null
    }

    /** First Ghost TV found on the network (last one used preferred), or null after a few seconds. */
    private fun discover(): Pair<String, Int>? {
        status.value = Status.Searching
        val nsd = app.getSystemService(NsdManager::class.java) ?: return null
        val q = java.util.concurrent.ArrayBlockingQueue<Pair<String, Int>>(4)
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) {}
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onServiceLost(i: NsdServiceInfo) {}
            override fun onServiceFound(i: NsdServiceInfo) {
                @Suppress("DEPRECATION")
                fun resolve(again: Int): Unit = nsd.resolveService(i, object : NsdManager.ResolveListener {
                    // Busy with another one, or no answer yet: asked again.
                    override fun onResolveFailed(x: NsdServiceInfo, e: Int) { if (again > 0) main.postDelayed({ runCatching { resolve(again - 1) } }, 400) }
                    override fun onServiceResolved(r: NsdServiceInfo) {
                        @Suppress("DEPRECATION") val all = if (Build.VERSION.SDK_INT >= 34) r.hostAddresses else listOfNotNull(r.host)
                        // The plain address first: a link-local one can't be connected to like this.
                        val h = (all.firstOrNull { it is java.net.Inet4Address } ?: all.firstOrNull { !it.isLinkLocalAddress })?.hostAddress ?: return
                        q.offer(h to r.port)
                    }
                })
                resolve(5)
            }
        }
        runCatching { nsd.discoverServices("_ghostremote._tcp", NsdManager.PROTOCOL_DNS_SD, l) }
        val last = prefs().getString("last", null)
        val first = q.poll(6, java.util.concurrent.TimeUnit.SECONDS)
        var pick = first
        if (first != null && last != null && "${first.first}:${first.second}" != last) {
            val more = q.poll(800, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (more != null && "${more.first}:${more.second}" == last) pick = more
        }
        runCatching { nsd.stopServiceDiscovery(l) }
        return pick
    }

    private fun session(host: String, port: Int) {
        val s = Socket(); s.connect(InetSocketAddress(host, port), 4000); s.tcpNoDelay = true
        sock = s
        val w = s.getOutputStream().bufferedWriter(); out = w
        send(JSONObject().put("t", "hello").put("name", deviceName()).put("token", prefs().getString("token", "")))
        val r = BufferedReader(InputStreamReader(s.getInputStream()))
        // Keepalive: notices a TV that went away (Wi-Fi off, TV unplugged).
        val ka = thread(isDaemon = true) { try { while (!s.isClosed) { Thread.sleep(15000); send(JSONObject().put("t", "ping")) } } catch (_: InterruptedException) {} }
        s.soTimeout = 45000
        try {
            while (wanted()) {
                val line = r.readLine() ?: break
                heardAt = android.os.SystemClock.elapsedRealtime()
                val m = runCatching { JSONObject(line) }.getOrNull() ?: continue
                when (m.optString("t")) {
                    "ok" -> {
                        m.optString("token").takeIf { it.isNotEmpty() }?.let { prefs().edit().putString("token", it).apply() }
                        prefs().edit().putString("last", "$host:$port").apply()
                        status.value = Status.Connected(m.optString("tv", "Ghost TV"))
                        askLook(); send(JSONObject().put("t", "apps"))
                    }
                    "pair" -> status.value = Status.NeedCode
                    "badcode" -> status.value = Status.BadCode
                    "media" -> media.value = parseMedia(m)
                    "look" -> Look.fromTv(m)
                    "apps" -> runCatching { gotApps(m.getJSONArray("list"), ask = true) }.onFailure { Log.w(TAG, "apps", it) }
                    "icon" -> runCatching { gotIcon(m) }.onFailure { Log.w(TAG, "icon", it) }
                    "input" -> input.tryEmit(m.optString("text"))
                }
            }
        } finally { ka.interrupt(); runCatching { s.close() } }
    }

    private fun parseMedia(m: JSONObject): Media? {
        if (m.optBoolean("none")) { lastArt = null; lastArt64 = ""; return null }
        val title = m.optString("title")
        val art = m.optString("art").takeIf { it.isNotEmpty() }?.let { b64 ->
            if (b64 == lastArt64 && lastArt != null) lastArt
            else runCatching { Base64.decode(b64, Base64.DEFAULT).let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull()
        }
        lastArt = art; lastArt64 = m.optString("art")
        return Media(title, m.optString("sub"), m.optBoolean("playing"), m.optLong("pos"), m.optLong("dur"),
            android.os.SystemClock.elapsedRealtime(), art, m.optString("app"))
    }

    fun send(o: JSONObject) {
        val w = out ?: return
        io.execute { runCatching { synchronized(w) { w.write(o.toString()); w.write("\n"); w.flush() } } }
    }

    // ---- What the screens send ----
    fun key(k: String, long: Boolean = false) = send(JSONObject().put("t", "key").put("k", k).put("long", long))
    fun text(t: String, enter: Boolean) = send(JSONObject().put("t", "text").put("text", t).put("enter", enter))
    fun live(t: String) = send(JSONObject().put("t", "live").put("text", t))
    fun liveDone(enter: Boolean) = send(JSONObject().put("t", "livedone").put("enter", enter))
    fun clip(t: String) = send(JSONObject().put("t", "clip").put("text", t))
    fun mediaCmd(a: String, pos: Long = -1) = send(JSONObject().put("t", "media").put("a", a).put("pos", pos))
    fun open(what: String) = send(JSONObject().put("t", "open").put("what", what))
    fun launch(pkg: String) = send(JSONObject().put("t", "launch").put("p", pkg))
    fun askLook() = send(JSONObject().put("t", "look"))
    fun ask(q: String) = send(JSONObject().put("t", "ask").put("text", q))
    fun code(c: String) = send(JSONObject().put("t", "code").put("code", c))
}
