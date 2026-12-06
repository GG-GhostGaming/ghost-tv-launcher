package online.ghostnode.tvlauncher

import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.cert.X509Certificate
import java.util.concurrent.Executors
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

/**
 * Google Home "now playing" for Ghost TV's player, with no Google registration.
 *
 * Google Home only lists cast sessions (and registered apps). So while the player is
 * open, Ghost TV casts to its own TV: the free Default Media Receiver plays a silent
 * audio stream that Ghost TV generates on the loopback (127.0.0.1), exactly as long as
 * the video, carrying its title, show and artwork. The Cast player keeps running in
 * the background (it's playing audio), our player stays on top.
 *
 * Both are kept in step: Ghost TV's play/pause/seek are sent to the Cast session, and
 * play/pause/seek/stop from Google Home (or any cast sender, Home Assistant's cast
 * integration...) come back through [Listener].
 *
 * Cost: one TLS socket to the TV's Cast service, and silence at 4 kHz 8-bit (4 KB/s)
 * served from memory over the loopback, only while the player is open.
 */
class CastDecoy(private val listener: Listener) {
    interface Listener {
        /** The Cast player is up and playing: put our player back on top. */
        fun decoyReady()
        fun remotePlay()
        fun remotePause()
        fun remoteSeek(ms: Long)
        /** "Stop casting" in Google Home. */
        fun remoteStop()
        /** Google Home's next/previous: play Jellyfin item [id]. */
        fun remoteSkip(id: String) {}
        /** Couldn't reach the TV's Cast service (or it dropped us). */
        fun failed() {}
    }

    data class Meta(
        val id: String, val title: String, val subtitle: String?, val series: String?,
        val season: Int?, val episode: Int?, val image: String?, val durationMs: Long, val episodeType: Boolean,
    )

    companion object {
        /** A player is open (its session is live, not left over). */
        @Volatile var active = 0
        /** The TV's Cast receiver app (its screen comes to the front when a session starts). */
        const val CAST_PKG = "com.google.android.apps.mediashell"

        /**
         * Ghost TV was closed without ending its Cast session (an update, a crash): stop
         * a Default Media Receiver session that plays one of our loopback streams.
         * Someone else's cast is left alone.
         */
        fun sweep() = thread(isDaemon = true, name = "decoy-sweep") {
            if (active > 0) return@thread
            val d = CastDecoy(object : Listener {
                override fun decoyReady() {}; override fun remotePlay() {}; override fun remotePause() {}
                override fun remoteSeek(ms: Long) {}; override fun remoteStop() {}
            })
            try { d.sweepOrphan() } catch (t: Throwable) { Log.i(TAG, "sweep: ${t.message}") } finally { d.closed = true; runCatching { d.sock?.close() } }
        }
        private const val TAG = "GhostDecoy"
        private const val APP = "CC1AD845" // Default Media Receiver
        private const val NS_CONN = "urn:x-cast:com.google.cast.tp.connection"
        private const val NS_BEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
        private const val NS_RCV = "urn:x-cast:com.google.cast.receiver"
        private const val NS_MEDIA = "urn:x-cast:com.google.cast.media"
        private const val SRC = "sender-ghosttv"
        private const val RATE = 4000 // samples/s, 8-bit mono: 4 KB/s of silence
    }

    private val io = Executors.newSingleThreadExecutor { Thread(it, "decoy-send").apply { isDaemon = true } }
    @Volatile var sock: SSLSocket? = null
    @Volatile var closed = false
    private var server: ServerSocket? = null
    @Volatile private var durationMs = 0L
    private var loadSeq = 0
    private var requestId = 100

    @Volatile private var transportId: String? = null
    @Volatile private var sessionId: String? = null
    @Volatile private var mediaSessionId: Int? = null
    @Volatile private var pendingLoad: JSONObject? = null
    @Volatile private var readySent = false

    // What the Cast session is doing, to tell Google Home's changes from ours.
    @Volatile private var lastState: String? = null
    @Volatile private var lastTimeS = 0.0
    @Volatile private var lastAt = 0L
    @Volatile private var ignoreUntil = 0L

    /** Starts the Cast player (shows its screen briefly: the caller covers it). */
    fun start() {
        // The stream server first: a load can be sent right after start() (a restart),
        // and its address needs the server's port.
        try { startServer() } catch (t: Throwable) { Log.w(TAG, "stream server failed", t) }
        thread(isDaemon = true, name = "decoy") { connect() }
    }

    /** Our session is up on the TV's Cast receiver. */
    val live get() = transportId != null && !closed

    private fun connect() {
        try {
            val ctx = SSLContext.getInstance("TLS")
            ctx.init(null, arrayOf<TrustManager>(TrustAll), null)
            // The TV's own Cast service; its certificate is self-signed.
            val s = ctx.socketFactory.createSocket("127.0.0.1", 8009) as SSLSocket
            s.soTimeout = 0; s.startHandshake(); sock = s
            send("receiver-0", NS_CONN, JSONObject().put("type", "CONNECT"))
            send("receiver-0", NS_RCV, JSONObject().put("type", "LAUNCH").put("appId", APP).put("requestId", ++requestId))
            thread(isDaemon = true, name = "decoy-beat") {
                var n = 0
                while (!closed) {
                    Thread.sleep(1000)
                    if (++n % 5 == 0) send("receiver-0", NS_BEAT, JSONObject().put("type", "PING"))
                    if (n % 4 == 0) transportId?.let { send(it, NS_MEDIA, JSONObject().put("type", "GET_STATUS").put("requestId", ++requestId)) }
                }
            }
            read(s.inputStream)
        } catch (t: Throwable) { if (!closed) { Log.w(TAG, "cast connection ended", t); listener.failed() } }
    }

    /**
     * Title, artwork and length of what's playing; (re)loads the silent stream at [posMs].
     * [prev] / [next] (the neighbouring episodes) go in the Cast queue, so Google Home's
     * previous/next buttons work: a skip there comes back as [Listener.remoteSkip].
     */
    fun load(m: Meta, prev: Meta?, next: Meta?, posMs: Long, playing: Boolean) {
        durationMs = m.durationMs.coerceAtLeast(1000)
        val seq = ++loadSeq
        val items = JSONArray()
        listOfNotNull(prev, m, next).forEach { items.put(JSONObject().put("media", media(it, seq)).put("autoplay", true)) }
        val req = JSONObject().put("type", "LOAD").put("media", media(m, seq))
            .put("autoplay", playing).put("currentTime", posMs / 1000.0)
        if (prev != null || next != null)
            req.put("queueData", JSONObject().put("items", items).put("startIndex", if (prev != null) 1 else 0).put("repeatMode", "REPEAT_OFF"))
        currentId = m.id; queueIds.clear()
        ignoreUntil = SystemClock.elapsedRealtime() + 4000
        val tid = transportId
        Log.i(TAG, "load ${m.title} ${durationMs}ms at ${posMs}ms prev=${prev?.id} next=${next?.id}")
        if (tid == null) pendingLoad = req else send(tid, NS_MEDIA, req.put("requestId", ++requestId))
    }

    private fun media(m: Meta, seq: Int): JSONObject {
        val md = JSONObject()
        if (m.episodeType) {
            md.put("metadataType", 2).put("title", m.title)
            m.series?.let { md.put("seriesTitle", it) }
            m.season?.let { md.put("season", it) }
            m.episode?.let { md.put("episode", it) }
            md.put("subtitle", m.subtitle ?: m.series ?: "Ghost TV")
        } else {
            md.put("metadataType", 1).put("title", m.title).put("subtitle", m.subtitle ?: "Ghost TV")
        }
        m.image?.let { md.put("images", JSONArray().put(JSONObject().put("url", it))) }
        val ms = m.durationMs.coerceAtLeast(1000)
        return JSONObject()
            .put("contentId", "http://127.0.0.1:${server?.localPort ?: 0}/ghost/$seq/${m.id}/$ms.wav")
            .put("contentType", "audio/wav").put("streamType", "BUFFERED")
            .put("duration", ms / 1000.0).put("metadata", md)
    }

    /** The Jellyfin item a queue entry plays (from its stream address). */
    private fun ghostId(media: JSONObject?): String? =
        media?.optString("contentId")?.let { Regex("/ghost/[0-9]+/([^/]+)/").find(it)?.groupValues?.get(1) }

    @Volatile private var currentId: String? = null
    @Volatile private var lastEntry = -2
    private val queueIds = HashMap<Int, String>()

    /** Our player changed: tell the Cast session (unless it's already there). */
    fun sync(playing: Boolean, posMs: Long, seeked: Boolean) {
        val tid = transportId ?: return; val ms = mediaSessionId ?: return
        val now = SystemClock.elapsedRealtime()
        if (seeked && kotlin.math.abs(estimateS() * 1000 - posMs) > 1500) {
            ignoreUntil = now + 2500
            send(tid, NS_MEDIA, JSONObject().put("type", "SEEK").put("mediaSessionId", ms).put("currentTime", posMs / 1000.0).put("requestId", ++requestId))
        }
        val castPlaying = lastState == "PLAYING" || lastState == "BUFFERING"
        if (playing != castPlaying) {
            ignoreUntil = now + 2500
            send(tid, NS_MEDIA, JSONObject().put("type", if (playing) "PLAY" else "PAUSE").put("mediaSessionId", ms).put("requestId", ++requestId))
        }
    }

    /** Called now and then: pull the Cast timeline back if it drifted (buffering, decoder start...). */
    fun drift(posMs: Long, playing: Boolean) {
        if (SystemClock.elapsedRealtime() < ignoreUntil || lastState == null) return
        if (kotlin.math.abs(estimateS() * 1000 - posMs) > 2500) sync(playing, posMs, seeked = true)
    }

    fun stop() {
        if (closed) return
        closed = true
        val sid = sessionId
        io.execute {
            try { if (sid != null) write("receiver-0", NS_RCV, JSONObject().put("type", "STOP").put("sessionId", sid).put("requestId", ++requestId)) } catch (_: Throwable) {}
            try { sock?.close() } catch (_: Throwable) {}
            try { server?.close() } catch (_: Throwable) {}
        }
        io.shutdown()
    }

    private fun estimateS(): Double {
        val playing = lastState == "PLAYING"
        return lastTimeS + if (playing) (SystemClock.elapsedRealtime() - lastAt) / 1000.0 else 0.0
    }

    // ---- Cast messages -----------------------------------------------------------

    private fun sweepOrphan() {
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf<TrustManager>(TrustAll), null)
        val s = ctx.socketFactory.createSocket("127.0.0.1", 8009) as SSLSocket
        s.soTimeout = 4000; s.startHandshake(); sock = s
        write("receiver-0", NS_CONN, JSONObject().put("type", "CONNECT"))
        write("receiver-0", NS_RCV, JSONObject().put("type", "GET_STATUS").put("requestId", 1))
        val din = DataInputStream(s.inputStream)
        var sid: String? = null
        val until = SystemClock.elapsedRealtime() + 4000
        while (SystemClock.elapsedRealtime() < until) {
            val len = din.readInt(); if (len <= 0 || len > 1_000_000) return
            val b = ByteArray(len); din.readFully(b)
            val f = parse(b)
            val ns = (f[4] as? ByteArray)?.toString(Charsets.UTF_8) ?: continue
            val j = runCatching { JSONObject((f[6] as? ByteArray)?.toString(Charsets.UTF_8) ?: "") }.getOrNull() ?: continue
            if (ns == NS_RCV) {
                val apps = j.optJSONObject("status")?.optJSONArray("applications") ?: return
                val app = (0 until apps.length()).mapNotNull { apps.optJSONObject(it) }.firstOrNull { it.optString("appId") == APP } ?: return
                sid = app.optString("sessionId"); val tid = app.optString("transportId")
                write(tid, NS_CONN, JSONObject().put("type", "CONNECT"))
                write(tid, NS_MEDIA, JSONObject().put("type", "GET_STATUS").put("requestId", 2))
            } else if (ns == NS_MEDIA && j.optString("type") == "MEDIA_STATUS") {
                val st = j.optJSONArray("status")?.optJSONObject(0)
                val id = st?.optJSONObject("media")?.optString("contentId") ?: ""
                if (sid != null && id.startsWith("http://127.0.0.1:") && id.contains("/ghost/") && active == 0) {
                    Log.i(TAG, "stopping a left-over Ghost TV cast session")
                    write("receiver-0", NS_RCV, JSONObject().put("type", "STOP").put("sessionId", sid).put("requestId", 3))
                    Thread.sleep(300)
                }
                return
            }
        }
    }

    private fun read(input: InputStream) {
        val din = DataInputStream(input)
        while (!closed) {
            val len = din.readInt()
            if (len <= 0 || len > 1_000_000) throw IllegalStateException("bad frame $len")
            val b = ByteArray(len); din.readFully(b)
            val f = parse(b)
            val src = (f[2] as? ByteArray)?.toString(Charsets.UTF_8) ?: continue
            val ns = (f[4] as? ByteArray)?.toString(Charsets.UTF_8) ?: continue
            val payload = (f[6] as? ByteArray)?.toString(Charsets.UTF_8) ?: continue
            val j = runCatching { JSONObject(payload) }.getOrNull() ?: continue
            when (ns) {
                NS_BEAT -> if (j.optString("type") == "PING") send(src, NS_BEAT, JSONObject().put("type", "PONG"))
                NS_RCV -> onReceiver(j)
                NS_MEDIA -> onMedia(j)
            }
        }
    }

    private fun onReceiver(j: JSONObject) {
        val st = j.optJSONObject("status") ?: return
        val apps = st.optJSONArray("applications")
        var app: JSONObject? = null
        if (apps != null) for (i in 0 until apps.length()) apps.optJSONObject(i)?.let { if (it.optString("appId") == APP) app = it }
        val a = app
        if (a == null) {
            // Our session went away while the player is open: "Stop casting" (or another cast took over).
            if (transportId != null && !closed) { Log.i(TAG, "cast session ended from outside"); transportId = null; listener.remoteStop() }
            return
        }
        val tid = a.optString("transportId")
        if (tid.isNotEmpty() && tid != transportId) {
            Log.i(TAG, "cast app up")
            transportId = tid; sessionId = a.optString("sessionId")
            send(tid, NS_CONN, JSONObject().put("type", "CONNECT"))
            pendingLoad?.let { pendingLoad = null; send(tid, NS_MEDIA, it.put("requestId", ++requestId)) }
        }
    }

    private fun onMedia(j: JSONObject) {
        if (j.optString("type") != "MEDIA_STATUS") {
            if (j.optString("type") == "LOAD_FAILED") { Log.w(TAG, "load failed: $j"); if (!readySent && !closed) listener.failed() }
            return
        }
        val arr = j.optJSONArray("status") ?: return
        val s = arr.optJSONObject(0) ?: return
        if (s.has("mediaSessionId")) mediaSessionId = s.optInt("mediaSessionId")
        val state = s.optString("playerState")
        val t = s.optDouble("currentTime", lastTimeS)
        val now = SystemClock.elapsedRealtime()
        if (!readySent && (state == "PLAYING" || state == "PAUSED")) { readySent = true; Log.i(TAG, "silent stream $state"); listener.decoyReady() }
        // Which queue entry is playing: next/previous pressed in Google Home?
        s.optJSONArray("items")?.let { a -> for (k in 0 until a.length()) a.optJSONObject(k)?.let { e -> ghostId(e.optJSONObject("media"))?.let { queueIds[e.optInt("itemId")] = it } } }
        val playingId = ghostId(s.optJSONObject("media")) ?: if (s.has("currentItemId")) queueIds[s.optInt("currentItemId")] else null
        if (playingId != null && currentId != null && playingId != currentId) {
            Log.i(TAG, "queue moved to $playingId")
            currentId = playingId
            ignoreUntil = now + 4000; lastState = null
            listener.remoteSkip(playingId)
            return
        }
        // A (re)loaded queue entry: new baseline, nothing to follow (its first statuses read 0:00).
        val entry = if (s.has("currentItemId")) s.optInt("currentItemId") else -1
        if (entry != lastEntry) { lastEntry = entry; lastState = null }
        if (state == "IDLE" || (state == "BUFFERING" && t == 0.0)) return
        val prev = lastState
        val predicted = estimateS()
        if (now >= ignoreUntil && prev != null && state != "IDLE") {
            if (prev == "PLAYING" && state == "PAUSED") listener.remotePause()
            else if (prev == "PAUSED" && (state == "PLAYING" || state == "BUFFERING")) listener.remotePlay()
            if (kotlin.math.abs(t - predicted) > 3.0) listener.remoteSeek((t * 1000).toLong())
        }
        if (state != "IDLE") { lastState = state; lastTimeS = t; lastAt = now }
    }

    private fun send(dst: String, ns: String, payload: JSONObject) {
        if (closed && ns != NS_RCV) return
        try { io.execute { try { write(dst, ns, payload) } catch (t: Throwable) { Log.w(TAG, "send failed", t) } } } catch (_: Throwable) {}
    }

    private fun write(dst: String, ns: String, payload: JSONObject) {
        val s = sock ?: return
        val body = ByteArrayOutputStream()
        fun varint(v0: Long) { var v = v0; while (true) { val b = (v and 0x7f).toInt(); v = v ushr 7; if (v == 0L) { body.write(b); return }; body.write(b or 0x80) } }
        fun str(n: Int, v: String) { val bytes = v.toByteArray(); varint(((n shl 3) or 2).toLong()); varint(bytes.size.toLong()); body.write(bytes) }
        fun num(n: Int, v: Int) { varint((n shl 3).toLong()); varint(v.toLong()) }
        num(1, 0); str(2, SRC); str(3, dst); str(4, ns); num(5, 0); str(6, payload.toString())
        val b = body.toByteArray()
        synchronized(s) {
            val out = s.outputStream
            out.write(byteArrayOf((b.size ushr 24).toByte(), (b.size ushr 16).toByte(), (b.size ushr 8).toByte(), b.size.toByte()))
            out.write(b); out.flush()
        }
    }

    private fun parse(b: ByteArray): Map<Int, Any> {
        val out = HashMap<Int, Any>(); var i = 0
        fun varint(): Long { var v = 0L; var s = 0; while (true) { val c = b[i++].toInt() and 0xff; v = v or ((c and 0x7f).toLong() shl s); s += 7; if (c and 0x80 == 0) return v } }
        while (i < b.size) {
            val k = varint(); val n = (k ushr 3).toInt()
            when ((k and 7).toInt()) {
                0 -> out[n] = varint()
                2 -> { val l = varint().toInt(); out[n] = b.copyOfRange(i, i + l); i += l }
                else -> return out
            }
        }
        return out
    }

    private object TrustAll : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    // ---- Silent WAV over the loopback ---------------------------------------------

    private fun startServer() {
        val ss = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")); server = ss
        thread(isDaemon = true, name = "decoy-http") {
            while (!ss.isClosed) {
                val c = try { ss.accept() } catch (_: Throwable) { break }
                thread(isDaemon = true, name = "decoy-http-c") { try { serve(c) } catch (_: Throwable) {} finally { runCatching { c.close() } } }
            }
        }
    }

    private fun serve(c: Socket) {
        c.soTimeout = 20_000
        val inp = c.getInputStream()
        fun line(): String? {
            val sb = StringBuilder()
            while (true) { val ch = inp.read(); if (ch < 0) return if (sb.isEmpty()) null else sb.toString(); if (ch == '\n'.code) return sb.toString().trimEnd('\r'); sb.append(ch.toChar()) }
        }
        val req = line() ?: return
        var range: String? = null
        while (true) { val l = line() ?: break; if (l.isEmpty()) break; if (l.startsWith("range:", true)) range = l.substringAfter(':').trim() }
        val head = req.startsWith("HEAD")
        // Length from the URL (/ghost/<n>/<ms>.wav), so an old request can't change the timeline.
        val ms = Regex("/(\\d+)\\.wav").find(req)?.groupValues?.get(1)?.toLongOrNull() ?: durationMs
        val data = ms * RATE / 1000
        val total = 44 + data
        var start = 0L; var end = total - 1
        range?.let { r ->
            Regex("bytes=(\\d*)-(\\d*)").find(r)?.let { m ->
                val a = m.groupValues[1]; val z = m.groupValues[2]
                if (a.isNotEmpty()) { start = a.toLong(); if (z.isNotEmpty()) end = minOf(z.toLong(), total - 1) }
                else if (z.isNotEmpty()) start = total - z.toLong()
            }
        }
        val out = BufferedOutputStream(c.getOutputStream(), 16 * 1024)
        val partial = range != null
        val hdr = StringBuilder()
            .append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            .append("Content-Type: audio/wav\r\nAccept-Ranges: bytes\r\nAccess-Control-Allow-Origin: *\r\nCache-Control: no-store\r\n")
            .append("Content-Length: ").append(end - start + 1).append("\r\n")
        if (partial) hdr.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(total).append("\r\n")
        hdr.append("Connection: close\r\n\r\n")
        out.write(hdr.toString().toByteArray(Charsets.ISO_8859_1))
        if (!head) {
            val wav = wavHeader(data)
            var p = start
            while (p <= end && p < 44) { out.write(wav[p.toInt()].toInt()); p++ }
            val chunk = ByteArray(8192) { 0x80.toByte() } // 8-bit PCM silence
            while (p <= end) {
                val n = minOf(chunk.size.toLong(), end - p + 1).toInt()
                out.write(chunk, 0, n); p += n
            }
        }
        out.flush()
    }

    private fun wavHeader(data: Long): ByteArray {
        val d = data.coerceAtMost(0xFFFFFFFFL - 36)
        fun le32(v: Long) = byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte())
        fun le16(v: Int) = byteArrayOf(v.toByte(), (v ushr 8).toByte())
        val o = ByteArrayOutputStream()
        o.write("RIFF".toByteArray()); o.write(le32(36 + d)); o.write("WAVEfmt ".toByteArray())
        o.write(le32(16)); o.write(le16(1)); o.write(le16(1)); o.write(le32(RATE.toLong())); o.write(le32(RATE.toLong()))
        o.write(le16(1)); o.write(le16(8)); o.write("data".toByteArray()); o.write(le32(d))
        return o.toByteArray()
    }
}

/**
 * Black full-screen cover over the Cast player's screen while it starts (it comes to
 * the front for a moment). An accessibility overlay from Ghost TV's key service;
 * without the service nothing is drawn and the cast screen just shows briefly.
 */
object DecoyCover {
    private var view: android.view.View? = null

    /** [pic]: the paused video frame, shown where it was on screen ([at]), so the screen doesn't go black. */
    fun show(pic: android.graphics.Bitmap? = null, at: android.graphics.Rect? = null) {
        if (view != null) return
        val svc = HeadsUp.service ?: return
        try {
            val wm = svc.getSystemService(android.view.WindowManager::class.java)
            val v = android.widget.FrameLayout(svc).apply { setBackgroundColor(android.graphics.Color.BLACK) }
            if (pic != null && at != null) v.addView(android.widget.ImageView(svc).apply {
                setImageBitmap(pic); scaleType = android.widget.ImageView.ScaleType.FIT_XY
            }, android.widget.FrameLayout.LayoutParams(at.width(), at.height()).apply { leftMargin = at.left; topMargin = at.top })
            val lp = android.view.WindowManager.LayoutParams(
                android.view.WindowManager.LayoutParams.MATCH_PARENT, android.view.WindowManager.LayoutParams.MATCH_PARENT,
                android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                android.graphics.PixelFormat.OPAQUE)
            wm.addView(v, lp); view = v
        } catch (t: Throwable) { Log.w("GhostDecoy", "cover failed", t) }
    }

    fun hide() {
        val v = view ?: return; view = null
        val wm = HeadsUp.service?.getSystemService(android.view.WindowManager::class.java) ?: return
        v.animate().alpha(0f).setDuration(200).withEndAction { runCatching { wm.removeView(v) } }.start()
    }
}
