package online.ghostnode.tvlauncher

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.math.BigInteger
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/**
 * Quick Share receiver: the TV shows up in an Android phone's Quick Share (Samsung Galaxy
 * phones included, which speak Google's Quick Share to non-Samsung devices) when both are on
 * the same network. Links play here (YouTube in Ghost TV's player), other links and text show
 * on screen, files go to Downloads. Each share asks first (OK accepts, Back declines), unless
 * you chose "always" for that phone.
 *
 * The protocol (mDNS advert, UKEY2 handshake, AES-CBC + HMAC frames) follows NearDrop by grishka
 * (public domain), which documented Google's Nearby Share; message layouts are Google's
 * Apache-2.0 .proto files, hand-encoded here.
 */
object QuickShare {
    private const val TAG = "GhostQuickShare"
    private const val SERVICE_TYPE = "_FC9F5ED42C8A._tcp"
    private const val PREFS = "quickshare"
    private const val UNKNOWN = "a phone"
    private val rnd = SecureRandom()

    @Volatile private var server: ServerSocket? = null
    private var nsd: NsdManager? = null
    private var reg: NsdManager.RegistrationListener? = null
    private lateinit var app: Context

    fun on(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("on", true)
    fun name(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("name", null) ?: "Ghost TV"
    // ---- Authorized phones: asked once, then shares come straight in until you revoke ---------

    /** A phone you said yes to: when first, when it last shared, how many shares. */
    class Device(val name: String, val first: Long, val last: Long, val count: Int)

    private fun deviceJson(ctx: Context): org.json.JSONObject {
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val o = runCatching { org.json.JSONObject(sp.getString("devices", "{}")!!) }.getOrDefault(org.json.JSONObject())
        // Phones trusted before the log existed.
        val old = sp.getStringSet("trusted", null)
        if (old != null) {
            val now = System.currentTimeMillis()
            old.forEach { if (!o.has(it)) o.put(it, org.json.JSONObject().put("first", now).put("last", 0L).put("count", 0)) }
            sp.edit().putString("devices", o.toString()).remove("trusted").apply()
        }
        return o
    }
    @Synchronized private fun saveDevices(ctx: Context, o: org.json.JSONObject) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("devices", o.toString()).apply()

    fun devices(ctx: Context): List<Device> = deviceJson(ctx).let { o ->
        o.keys().asSequence().map { k -> o.getJSONObject(k).let { Device(k, it.optLong("first"), it.optLong("last"), it.optInt("count")) } }
            .sortedByDescending { maxOf(it.last, it.first) }.toList()
    }
    fun trusted(ctx: Context): Set<String> = deviceJson(ctx).keys().asSequence().toSet()
    fun revoke(ctx: Context, name: String) { val o = deviceJson(ctx); o.remove(name); saveDevices(ctx, o); Log.i(TAG, "revoked $name") }
    fun forgetTrusted(ctx: Context) { saveDevices(ctx, org.json.JSONObject()); Log.i(TAG, "revoked all phones") }
    @Synchronized private fun trust(ctx: Context, device: String) {
        val o = deviceJson(ctx); val now = System.currentTimeMillis()
        if (!o.has(device)) o.put(device, org.json.JSONObject().put("first", now).put("last", 0L).put("count", 0))
        saveDevices(ctx, o); Log.i(TAG, "authorized $device")
    }
    @Synchronized private fun used(ctx: Context, device: String) {
        val o = deviceJson(ctx); val d = o.optJSONObject(device) ?: return
        d.put("last", System.currentTimeMillis()).put("count", d.optInt("count") + 1); saveDevices(ctx, o)
    }
    fun setOn(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("on", on).apply()
        if (on) start(ctx) else stop()
    }
    val running get() = server != null

    /** Starts listening and advertising (Home's always-on accessibility service calls this). */
    @Synchronized fun start(ctx: Context) {
        app = ctx.applicationContext
        if (server != null || !on(app)) return
        val ss = runCatching { ServerSocket(0) }.getOrElse { Log.w(TAG, "listen", it); return }
        server = ss
        thread(name = "quickshare-accept", isDaemon = true) {
            while (!ss.isClosed) {
                val s = runCatching { ss.accept() }.getOrNull() ?: break
                thread(name = "quickshare-conn", isDaemon = true) { runCatching { Conn(s).run() }.onFailure { Log.w(TAG, "connection", it) }; runCatching { s.close() } }
            }
        }
        advertise(ss.localPort)
        startBeacon()
        Log.i(TAG, "receiving as \"${name(app)}\" on port ${ss.localPort}")
    }

    @Synchronized fun stop() {
        stopBeacon()
        runCatching { reg?.let { nsd?.unregisterService(it) } }; reg = null
        runCatching { server?.close() }; server = null
        Log.i(TAG, "stopped")
    }

    // ---- BLE beacon -----------------------------------------------------------------------
    // Android phones start a Quick Share scan when they see this advertisement. Best-effort:
    // some TV Bluetooth chipsets can't advertise (no peripheral mode); mDNS still works then,
    // the phone just finds the TV a little slower once its own scan comes round.
    private var advertiser: android.bluetooth.le.BluetoothLeAdvertiser? = null
    private var advCb: android.bluetooth.le.AdvertiseCallback? = null

    private fun startBeacon() {
        val bt = runCatching { app.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter }.getOrNull()
        if (bt == null || !bt.isEnabled) { Log.i(TAG, "beacon: Bluetooth off"); return }
        if (!bt.isMultipleAdvertisementSupported) { Log.i(TAG, "beacon: this TV can't advertise BLE"); return }
        // Grant BLUETOOTH_ADVERTISE through Shizuku (it's a runtime permission, no UI here).
        if (app.checkSelfPermission(android.Manifest.permission.BLUETOOTH_ADVERTISE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            if (ShizukuShell.hasPermission()) ShizukuShell.exec("pm grant ${app.packageName} android.permission.BLUETOOTH_ADVERTISE")
            if (app.checkSelfPermission(android.Manifest.permission.BLUETOOTH_ADVERTISE) != android.content.pm.PackageManager.PERMISSION_GRANTED) { Log.i(TAG, "beacon: no advertise permission"); return }
        }
        val adv = bt.bluetoothLeAdvertiser ?: return
        advertiser = adv
        // Quick Share's BLE service data (fc 12 8e 01 42, then zeros) + 10 random bytes, under 0xFE2C.
        val data = byteArrayOf(0xFC.toByte(), 0x12, 0x8E.toByte(), 0x01, 0x42, 0, 0, 0, 0, 0, 0, 0, 0, 0) + rand(10)
        val settings = android.bluetooth.le.AdvertiseSettings.Builder()
            .setAdvertiseMode(android.bluetooth.le.AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(android.bluetooth.le.AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(false).build()
        val advData = android.bluetooth.le.AdvertiseData.Builder()
            .addServiceData(android.os.ParcelUuid(java.util.UUID.fromString("0000FE2C-0000-1000-8000-00805F9B34FB")), data).build()
        val cb = object : android.bluetooth.le.AdvertiseCallback() {
            override fun onStartSuccess(s: android.bluetooth.le.AdvertiseSettings) { Log.i(TAG, "beacon on") }
            override fun onStartFailure(e: Int) { Log.w(TAG, "beacon failed ($e)"); advertiser = null }
        }
        advCb = cb
        runCatching { adv.startAdvertising(settings, advData, cb) }.onFailure { Log.w(TAG, "beacon", it); advertiser = null }
    }

    private fun stopBeacon() {
        runCatching { advCb?.let { advertiser?.stopAdvertising(it) } }
        advertiser = null; advCb = null
    }

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    private fun advertise(port: Int) {
        val alnum = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
        val endpointId = ByteArray(4) { alnum[rnd.nextInt(alnum.length)].code.toByte() }
        // 0x23, endpoint id, the first 3 bytes of SHA-256("NearbySharing"), 0 0
        val instance = b64(byteArrayOf(0x23) + endpointId + byteArrayOf(0xFC.toByte(), 0x9F.toByte(), 0x5E, 0, 0))
        val info = NsdServiceInfo().apply {
            serviceName = instance; serviceType = SERVICE_TYPE; this.port = port
            setAttribute("n", b64(endpointInfo()))
        }
        val m = app.getSystemService(NsdManager::class.java); nsd = m
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) { Log.i(TAG, "advertised as ${i.serviceName}") }
            override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) { Log.w(TAG, "advert failed $e") }
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
        }
        reg = l
        m.registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
    }

    /** Version 0, visible, device type 3 (laptop: there's no TV type), 16 random bytes, name. */
    private fun endpointInfo(): ByteArray {
        val name = name(app).toByteArray().let { if (it.size > 255) it.copyOf(255) else it }
        return byteArrayOf((3 shl 1).toByte()) + ByteArray(16).also { rnd.nextBytes(it) } + byteArrayOf(name.size.toByte()) + name
    }

    // ---- What a share does ----------------------------------------------------------------

    private val ui = Handler(Looper.getMainLooper())
    /**
     * A share arriving while the TV is off: wake it (as the remote's power button would) and
     * wait for the screen, so the prompt can be seen and the video / link opens on a screen
     * that's on. Android doesn't start activities for a sleeping TV. Runs on the share's thread.
     */
    private fun wakeForShare() {
        val pm = app.getSystemService(android.os.PowerManager::class.java) ?: return
        if (pm.isInteractive) return
        Log.i(TAG, "share while the TV is off: waking it")
        if (!online.ghostnode.tvlauncher.core.Shell.available) runCatching {
            @Suppress("DEPRECATION")
            pm.newWakeLock(android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP, "ghost:share").acquire(5000)
        }
        online.ghostnode.tvlauncher.core.Power.wakeAndWait()
        // Home comes back up first; opening on top of it right away can be lost in the wake-up.
        Thread.sleep(1500)
        Log.i(TAG, "awake for the share: ${pm.isInteractive}")
    }

    private fun toast(s: String) = ui.post { android.widget.Toast.makeText(app, s, android.widget.Toast.LENGTH_LONG).show() }

    private fun handleText(text: String, from: String) {
        val t = text.trim()
        Log.i(TAG, "text from $from (${t.length} chars)")
        val link = Regex("https?://\\S+").find(t)?.value
        val yt = YouTubePlugin.videoId(link ?: t)
        ui.post {
            when {
                // Shared from the YouTube Music app: its own player (no video), not the video player.
                link != null && YtMusic.link(link) != null -> online.ghostnode.tvlauncher.core.Open.music(link)
                yt != null -> online.ghostnode.tvlauncher.core.Open.youtube(yt, YouTubePlugin.startMs(link ?: t))
                link != null -> if (!online.ghostnode.tvlauncher.core.Open.link(link)) online.ghostnode.tvlauncher.core.Clipboard.set(t, from)
                // Plain text (e.g. "Share" on the phone's copy pop-up): onto the TV's clipboard.
                else -> online.ghostnode.tvlauncher.core.Clipboard.set(t, from)
            }
        }
    }

    // ---- Prompt (a phone's first share): OK authorizes it, Left just this once, Back declines ---

    @Volatile private var answer: ((Int) -> Unit)? = null
    /** Called from the accessibility service for every key: true = it was for the prompt. */
    fun promptKey(code: Int, down: Boolean): Boolean {
        val a = answer ?: return false
        val choice = when (code) {
            android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER, android.view.KeyEvent.KEYCODE_NUMPAD_ENTER,
            android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> 2
            android.view.KeyEvent.KEYCODE_DPAD_LEFT -> 1
            android.view.KeyEvent.KEYCODE_BACK, android.view.KeyEvent.KEYCODE_ESCAPE -> 0
            else -> return false
        }
        if (!down) { answer = null; a(choice) }
        return true
    }

    /** Answers the open prompt (test hook); false = none open. */
    fun answerPrompt(choice: Int): Boolean { val a = answer ?: return false; answer = null; a(choice); return true }

    /** A phone that told us its name (one that didn't can't be remembered, so it's asked each time). */
    private fun known(from: String) = from.isNotBlank() && from != UNKNOWN

    /**
     * An authorized phone's share comes straight in. A new phone (or one you revoked) is asked
     * once, with the PIN its screen shows: OK authorizes it for good (Settings › Quick Share
     * lists and revokes phones), Left accepts just this share, Back declines. Waits up to 30 s.
     * Returns 0 no, 1 yes this once, 2 yes and authorized.
     */
    private fun ask(from: String, what: String, pin: String): Int {
        if (known(from) && from in trusted(app)) { used(app, from); return 2 }
        val q = java.util.concurrent.ArrayBlockingQueue<Int>(1)
        answer = { q.offer(it) }
        HeadsUp.prompt("New phone: $from wants to share", what,
            if (known(from)) "Check the PIN matches your phone: $pin\nOK allow this phone from now on  ·  ← just this once  ·  Back decline"
            else "PIN $pin  ·  OK accept  ·  Back decline  (this phone didn't send its name, so it can't be remembered)")
        var r = q.poll(30, java.util.concurrent.TimeUnit.SECONDS) ?: 0
        answer = null
        HeadsUp.dismissPrompt()
        if (r == 2 && !known(from)) r = 1
        if (r == 2) { trust(app, from); used(app, from) }
        return r
    }

    // ---- One incoming share -----------------------------------------------------------------

    private class Conn(val s: Socket) {
        val inp = DataInputStream(s.getInputStream().buffered())
        val out = DataOutputStream(s.getOutputStream())
        var from = UNKNOWN
        var decKey = ByteArray(0); var encKey = ByteArray(0); var recvMac = ByteArray(0); var sendMac = ByteArray(0)
        var seqOut = 0; var seqIn = 0
        var pin = ""
        val buffers = HashMap<Long, ByteArrayOutputStream>()
        var textPayload: Long? = null
        val files = HashMap<Long, Pair<String, java.io.OutputStream>>()
        val saved = ArrayList<String>()
        var accepted = false
        var done = false

        fun read(): ByteArray {
            val n = inp.readInt()
            require(n in 0..(5 shl 20)) { "frame length $n" }
            return ByteArray(n).also { inp.readFully(it) }
        }
        fun send(b: ByteArray) = synchronized(out) { out.writeInt(b.size); out.write(b); out.flush() }

        fun run() {
            s.soTimeout = 60_000
            // 1. Connection request: who's sending.
            val req = Pb.parse(read()).msg(2)!!
            require(req.int(1) == 1) { "expected a connection request" }
            val info = req.msg(2)?.bytes(6)
            if (info != null && info.size > 18) {
                val n = info[17].toInt() and 0xFF
                if (info.size >= 18 + n) from = String(info, 18, n)
            }
            Log.i(TAG, "connection from $from (${s.inetAddress.hostAddress})")
            // 2. UKEY2 client init.
            val clientInitRaw = read()
            val ci = Pb.parse(clientInitRaw)
            require(ci.int(1) == 2) { "expected UKEY2 client init" }
            val init = Pb.parse(ci.bytes(2)!!)
            val commitment = init.all(3).map { Pb.parse(it as ByteArray) }.firstOrNull { it.int(1) == 100 }?.bytes(2)
                ?: error("no P-256 handshake offered")
            require(init.str(4) == "AES_256_CBC-HMAC_SHA256") { "next protocol ${init.str(4)}" }
            // 3. Server init with our P-256 key.
            val kpg = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
            val kp = kpg.generateKeyPair()
            val pub = kp.public as ECPublicKey
            val serverInitRaw = Pb.W().varint(1, 3).bytes(2, Pb.W().varint(1, 1).bytes(2, rand(32)).varint(3, 100)
                .bytes(4, Pb.W().varint(1, 1).bytes(2, Pb.W().bytes(1, pub.w.affineX.toByteArray()).bytes(2, pub.w.affineY.toByteArray()).out()).out()).out()).out()
            send(serverInitRaw)
            // 4. Client finish: check it matches the commitment, then ECDH.
            val clientFinishRaw = read()
            require(MessageDigest.getInstance("SHA-512").digest(clientFinishRaw).contentEquals(commitment)) { "commitment mismatch" }
            val cf = Pb.parse(clientFinishRaw)
            require(cf.int(1) == 4) { "expected UKEY2 client finish" }
            val gk = Pb.parse(Pb.parse(cf.bytes(2)!!).bytes(1)!!).msg(2)!!
            val peer = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(
                ECPoint(BigInteger(1, gk.bytes(1)!!), BigInteger(1, gk.bytes(2)!!)), pub.params))
            val ka = KeyAgreement.getInstance("ECDH").apply { init(kp.private); doPhase(peer, true) }
            val secret = MessageDigest.getInstance("SHA-256").digest(ka.generateSecret())
            val ukeyInfo = clientInitRaw + serverInitRaw
            val auth = hkdf(secret, "UKEY2 v1 auth".toByteArray(), ukeyInfo, 32)
            val next = hkdf(secret, "UKEY2 v1 next".toByteArray(), ukeyInfo, 32)
            pin = pinOf(auth)
            val d2dSalt = MessageDigest.getInstance("SHA-256").digest("D2D".toByteArray())
            val smSalt = MessageDigest.getInstance("SHA-256").digest("SecureMessage".toByteArray())
            val clientKey = hkdf(next, d2dSalt, "client".toByteArray(), 32)
            val serverKey = hkdf(next, d2dSalt, "server".toByteArray(), 32)
            decKey = hkdf(clientKey, smSalt, "ENC:2".toByteArray(), 32); recvMac = hkdf(clientKey, smSalt, "SIG:1".toByteArray(), 32)
            encKey = hkdf(serverKey, smSalt, "ENC:2".toByteArray(), 32); sendMac = hkdf(serverKey, smSalt, "SIG:1".toByteArray(), 32)
            // 5. Their connection response, then ours (plain), then everything is encrypted.
            val theirs = Pb.parse(read()).msg(2)
            require(theirs?.int(1) == 2) { "expected connection response" }
            send(Pb.W().varint(1, 1).bytes(2, Pb.W().varint(1, 2).bytes(3, Pb.W().varint(1, 0).varint(3, 1)
                .bytes(4, Pb.W().varint(1, 1).out()).out()).out()).out())
            sendSharing(Pb.W().varint(1, 3).bytes(4, Pb.W().bytes(1, rand(72)).bytes(2, rand(6)).out()))
            s.soTimeout = 120_000
            while (!done) secure(read())
            Log.i(TAG, "done with $from")
        }

        // ---- encrypted frames ----
        fun secure(raw: ByteArray) {
            val sm = Pb.parse(raw)
            val hb = sm.bytes(1)!!
            require(Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(recvMac, "HmacSHA256")) }.doFinal(hb).contentEquals(sm.bytes(2))) { "bad signature" }
            val hbm = Pb.parse(hb)
            val iv = hbm.msg(1)!!.bytes(5)!!
            val plain = Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(decKey, "AES"), IvParameterSpec(iv)) }.doFinal(hbm.bytes(2)!!)
            val d2d = Pb.parse(plain)
            seqIn++
            require(d2d.int(2) == seqIn) { "sequence ${d2d.int(2)}, expected $seqIn" }
            val v1 = Pb.parse(d2d.bytes(1)!!).msg(2) ?: return
            when (v1.int(1)) {
                3 -> payload(v1.msg(4)!!)
                5 -> sendOffline(Pb.W().varint(1, 5).bytes(6, Pb.W().varint(1, 1).out()))   // keep-alive: ack
                6 -> { done = true }                                                           // disconnection
            }
        }

        fun payload(p: Pb.M) {
            val h = p.msg(2) ?: return; val c = p.msg(3) ?: return
            val id = h.long(1); val type = h.int(2)
            val body = c.bytes(3) ?: ByteArray(0); val last = (c.int(1) and 1) == 1
            if (type == 2) {   // file
                val f = files[id] ?: return
                if (body.isNotEmpty()) f.second.write(body)
                if (last) { f.second.close(); files.remove(id); saved += f.first; if (files.isEmpty()) finish() }
                return
            }
            val b = buffers.getOrPut(id) { ByteArrayOutputStream() }
            b.write(body)
            if (!last) return
            buffers.remove(id)
            val data = b.toByteArray()
            if (id == textPayload) { handleText(String(data), from); finish(); return }
            files[id]?.let { it.second.write(data); it.second.close(); files.remove(id); saved += it.first; if (files.isEmpty()) finish(); return }
            sharing(Pb.parse(data))
        }

        fun sharing(f: Pb.M) {
            val v1 = f.msg(2) ?: return
            when (v1.int(1)) {
                3 -> sendSharing(Pb.W().varint(1, 4).bytes(5, Pb.W().varint(1, 3).out()))  // paired key: "unable" (no contacts)
                4 -> {}
                6 -> { Log.i(TAG, "$from cancelled"); disconnect() }
                1 -> intro(v1.msg(2)!!)
            }
        }

        fun intro(i: Pb.M) {
            val texts = i.all(2).map { Pb.parse(it as ByteArray) }
            val fileMetas = i.all(1).map { Pb.parse(it as ByteArray) }
            val what = when {
                texts.isNotEmpty() -> texts[0].str(2)?.takeIf { it.isNotBlank() } ?: "a link"
                fileMetas.size == 1 -> fileMetas[0].str(1) ?: "a file"
                fileMetas.isNotEmpty() -> "${fileMetas.size} files"
                else -> { reject(4); return }
            }
            // While the TV is off only a remembered phone may wake it; anyone else is turned away
            // without the screen coming on (a new phone has to share while the TV is on).
            if (!online.ghostnode.tvlauncher.core.Power.isOn && !(known(from) && from in trusted(app))) {
                Log.i(TAG, "TV is off and $from isn't a remembered phone: declined without waking")
                reject(2); return
            }
            wakeForShare()
            val answer = ask(from, what, pin)
            if (answer == 0) { Log.i(TAG, "declined $what from $from"); reject(2); return }
            if (texts.isNotEmpty()) textPayload = texts[0].long(4)
            for (fm in fileMetas) {
                val name = (fm.str(1) ?: "shared").replace('/', '_')
                files[fm.long(3)] = name to openDownload(name, fm.str(5) ?: "application/octet-stream")
            }
            accepted = true
            sendSharing(Pb.W().varint(1, 2).bytes(3, Pb.W().varint(1, 1).out()))
        }

        fun openDownload(name: String, mime: String): java.io.OutputStream {
            val r = app.contentResolver
            val v = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name)
                put(android.provider.MediaStore.Downloads.MIME_TYPE, mime)
            }
            if (android.os.Build.VERSION.SDK_INT < 29) error("saving files needs Android 10+")
            val uri = r.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: error("can't save $name")
            return r.openOutputStream(uri)!!
        }

        fun finish() {
            if (saved.isNotEmpty()) toast(if (saved.size == 1) "Saved ${saved[0]} from $from to Downloads" else "Saved ${saved.size} files from $from to Downloads")
            disconnect()
        }

        fun reject(status: Int) { sendSharing(Pb.W().varint(1, 2).bytes(3, Pb.W().varint(1, status).out())); disconnect() }

        fun disconnect() {
            runCatching { sendOffline(Pb.W().varint(1, 6).bytes(7, ByteArray(0))) }
            done = true
        }

        fun sendSharing(v1: Pb.W) {
            val frame = Pb.W().varint(1, 1).bytes(2, v1.out()).out()
            val id = rnd.nextLong()
            val header = Pb.W().varint(1, id).varint(2, 1).varint(3, frame.size.toLong()).varint(4, 0)
            sendOffline(Pb.W().varint(1, 3).bytes(4, Pb.W().varint(1, 1).bytes(2, header.out())
                .bytes(3, Pb.W().varint(1, 0).varint(2, 0).bytes(3, frame).out()).out()))
            sendOffline(Pb.W().varint(1, 3).bytes(4, Pb.W().varint(1, 1).bytes(2, header.out())
                .bytes(3, Pb.W().varint(1, 1).varint(2, frame.size.toLong()).out()).out()))
        }

        fun sendOffline(v1: Pb.W) {
            val frame = Pb.W().varint(1, 1).bytes(2, v1.out()).out()
            seqOut++
            val d2d = Pb.W().bytes(1, frame).varint(2, seqOut.toLong()).out()
            val iv = rand(16)
            val body = Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(encKey, "AES"), IvParameterSpec(iv)) }.doFinal(d2d)
            val header = Pb.W().varint(1, 1).varint(2, 2).bytes(5, iv).bytes(6, Pb.W().varint(1, 13).varint(2, 1).out())
            val hb = Pb.W().bytes(1, header.out()).bytes(2, body).out()
            val sig = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(sendMac, "HmacSHA256")) }.doFinal(hb)
            send(Pb.W().bytes(1, hb).bytes(2, sig).out())
        }
    }

    private fun rand(n: Int) = ByteArray(n).also { rnd.nextBytes(it) }

    private fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, len: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(if (salt.isEmpty()) ByteArray(32) else salt, "HmacSHA256"))
        val prk = mac.doFinal(ikm)
        mac.init(SecretKeySpec(prk, "HmacSHA256"))
        val out = ByteArrayOutputStream(); var t = ByteArray(0); var i = 1
        while (out.size() < len) { mac.update(t); mac.update(info); mac.update(i.toByte()); t = mac.doFinal(); out.write(t); i++ }
        return out.toByteArray().copyOf(len)
    }

    /** The 4-digit PIN both screens can show (same algorithm as Android's). */
    private fun pinOf(key: ByteArray): String {
        var hash = 0; var mult = 1
        for (b in key) { hash = (hash + b.toInt() * mult) % 9973; mult = (mult * 31) % 9973 }
        return "%04d".format(kotlin.math.abs(hash))
    }
}

/** Just enough protobuf: write fields, read a message into field number → values. */
internal object Pb {
    class W {
        private val o = ByteArrayOutputStream()
        private fun raw(v: Long) { var x = v; while (true) { if (x and 0x7FL.inv() == 0L) { o.write(x.toInt()); return }; o.write(((x and 0x7F) or 0x80).toInt()); x = x ushr 7 } }
        fun varint(f: Int, v: Long) = apply { raw((f shl 3).toLong()); raw(v) }
        fun varint(f: Int, v: Int) = varint(f, v.toLong())
        fun bytes(f: Int, b: ByteArray) = apply { raw(((f shl 3) or 2).toLong()); raw(b.size.toLong()); o.write(b) }
        fun out(): ByteArray = o.toByteArray()
    }

    class M(val f: Map<Int, List<Any>>) {
        fun all(n: Int) = f[n] ?: emptyList()
        fun long(n: Int) = (f[n]?.firstOrNull() as? Long) ?: 0L
        fun int(n: Int) = long(n).toInt()
        fun bytes(n: Int) = f[n]?.firstOrNull() as? ByteArray
        fun str(n: Int) = bytes(n)?.let { String(it) }
        fun msg(n: Int) = bytes(n)?.let { parse(it) }
    }

    fun parse(b: ByteArray): M {
        val m = HashMap<Int, MutableList<Any>>()
        var i = 0
        fun v(): Long { var r = 0L; var s = 0; while (true) { val c = b[i++].toInt() and 0xFF; r = r or ((c and 0x7F).toLong() shl s); if (c < 0x80) return r; s += 7 } }
        while (i < b.size) {
            val key = v(); val f = (key ushr 3).toInt()
            val value: Any = when ((key and 7).toInt()) {
                0 -> v()
                1 -> { i += 8; 0L }
                2 -> { val n = v().toInt(); b.copyOfRange(i, i + n).also { i += n } }
                5 -> { i += 4; 0L }
                else -> error("wire type ${key and 7}")
            }
            m.getOrPut(f) { ArrayList() }.add(value)
        }
        return M(m)
    }
}
