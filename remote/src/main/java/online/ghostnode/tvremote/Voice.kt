package online.ghostnode.tvremote

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal
import kotlin.concurrent.thread
import kotlin.math.sqrt

/**
 * The phone as the TV remote's microphone. The TV's own remote service (the one Google's phone
 * remote uses, on every Android TV) takes live sound and hands it to the TV's assistant, so
 * speaking here does what speaking into the remote does. It has its own pairing: once per phone,
 * with the 6-character code the TV shows.
 */
object Voice {
    enum class State { Idle, Connecting, Listening, NeedCode, BadCode }
    val state = MutableStateFlow(State.Idle)
    /** Something to tell. */
    val said = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** This TV can't take sound: the phone has to understand it instead. */
    val cannot = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    private const val TAG = "GhostVoice"
    private const val KEY = "tvvoice"
    private const val RATE = 8000
    private lateinit var app: Context
    private fun prefs() = app.getSharedPreferences("voice", Context.MODE_PRIVATE)
    private val codes = LinkedBlockingQueue<String>()
    private var now: Session? = null

    /** Listen until you stop talking; with [held], until [finish]. */
    @Synchronized fun start(ctx: Context, held: Boolean) {
        app = ctx.applicationContext
        if (state.value != State.Idle) return
        val host = TvLink.host ?: run { said.tryEmit("Not connected to the TV yet"); return }
        state.value = State.Connecting
        val s = Session(host, held); now?.close(); now = s
        thread(name = "voice", isDaemon = true) { s.run() }
    }
    @Synchronized fun finish() { now?.talking = false }
    fun code(c: String) { codes.offer(c) }
    fun cancelPairing() { codes.offer("") }

    // ---- One question ---------------------------------------------------------------------

    private class NotPaired : IOException("not paired")
    private class NoVoice : IOException("no voice")

    private class Session(val host: String, val held: Boolean) {
        @Volatile var talking = true
        @Volatile private var link: Link? = null
        private val sound = LinkedBlockingQueue<ByteArray>()
        fun close() { talking = false; link?.close() }

        fun run() {
            try {
                if (pinned() == null) { pair(host); return }
                val mic = thread(name = "voice-mic", isDaemon = true) { record() }
                try { talk() } finally { talking = false; mic.join(500) }
            } catch (e: NotPaired) {
                Log.i(TAG, "the TV doesn't know this phone (any more): pairing")
                talking = false; prefs().edit().remove("tv").apply()
                runCatching { pair(host) }.onFailure { failed(it) }
            } catch (e: Throwable) { failed(e) }
            finally { close(); idle() }
        }

        private fun failed(e: Throwable) {
            Log.w(TAG, "voice", e); talking = false
            if (e is NoVoice) cannot.tryEmit(Unit) else said.tryEmit("The TV didn't take the voice request. Try again.")
        }

        private fun idle() = synchronized(Voice) { if (now === this) state.value = State.Idle }

        /** The microphone, from the first moment: what's said while it connects isn't lost. */
        @SuppressLint("MissingPermission")
        private fun record() {
            val size = maxOf(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE)
            val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
            try {
                rec.startRecording()
                val b = ByteArray(RATE / 5)   // 100 ms
                val began = SystemClock.elapsedRealtime()
                var floor = Double.MAX_VALUE; var spoke = 0L
                while (talking) {
                    val n = rec.read(b, 0, b.size)
                    if (n <= 0) { Log.w(TAG, "microphone: $n"); break }
                    sound.offer(b.copyOf(n and 1.inv()))   // whole samples only
                    var sum = 0.0
                    for (i in 0 until n - 1 step 2) { val v = ((b[i + 1].toInt() shl 8) or (b[i].toInt() and 255)).toDouble(); sum += v * v }
                    val loud = sqrt(sum / (n / 2)); floor = minOf(floor, loud)
                    val t = SystemClock.elapsedRealtime()
                    if (loud > maxOf(floor * 3, 250.0)) spoke = t
                    // The TV says when it has heard enough; this is for when it doesn't.
                    if (t - began > 30_000 || !held && (if (spoke == 0L) t - began > 8000 else t - spoke > 2500)) break
                }
            } catch (e: Exception) { Log.w(TAG, "microphone", e) }
            finally { runCatching { rec.stop() }; rec.release(); talking = false; sound.offer(ByteArray(0)) }
        }

        private fun talk() {
            val began = SystemClock.elapsedRealtime()
            val l = try { Link(host, 6466, pinned()).also { link = it } } catch (e: SSLException) { throw NotPaired() }
            var known = false; var asked = false; var session = -1L; var ended = 0L
            var pressAt = Long.MAX_VALUE; var presses = 0
            var sender: Thread? = null
            while (true) {
                val t = SystemClock.elapsedRealtime()
                if (session < 0 && t - began > 9000) throw IOException("no answer to the voice button ($presses presses)")
                // Answered within 0.1 s when it arrives; pressed again when it didn't.
                if (session < 0 && t >= pressAt && presses < 4) { presses++; pressAt = t + 1500; l.key(84) }
                // Done here; the connection stays a moment, the TV may still be thinking.
                if (sender?.isAlive == false) { if (ended == 0L) { ended = t; idle() } else if (t - ended > 6000) return }
                val m = try { l.read(if (session < 0) 100 else 500) ?: continue }
                    catch (e: IOException) { if (!known && (e is SSLException || e is java.io.EOFException)) throw NotPaired(); if (ended > 0) return; throw e }
                m.sub(1)?.let { c ->
                    known = true
                    val can = c.num(1) ?: 0
                    if (can and 8L == 0L) throw NoVoice()
                    // Pings, buttons, voice, power: what it needs for this.
                    l.send(Proto().sub(1, Proto().num(1, can and 43L).sub(2, Proto().num(3, 1).str(4, "1").str(5, app.packageName).str(6, "1.0.0"))))
                    l.features = can and 43L
                }
                m.sub(2)?.let { l.send(Proto().sub(2, Proto().num(1, l.features))) }
                m.sub(8)?.let { l.send(Proto().sub(9, Proto().num(1, it.num(1) ?: 0))) }
                m.sub(40)?.let { on -> if (!asked) {
                    asked = true
                    // The TV makes a new input device for this connection and needs a moment to
                    // listen to it: a button pressed right away is lost.
                    Thread.sleep(400)
                    if (on.num(1) != 1L) { l.key(224); Thread.sleep(1500) }   // asleep: awake first
                    pressAt = 0
                } }
                m.sub(30)?.let { v -> if (session < 0) {
                    val id = v.num(1) ?: 0; session = id
                    l.send(Proto().sub(30, Proto().num(1, id)))
                    Log.i(TAG, "the TV listens (${SystemClock.elapsedRealtime() - began} ms after the tap, $presses presses)")
                    synchronized(Voice) { if (now === this) state.value = State.Listening }
                    sender = thread(name = "voice-send", isDaemon = true) { runCatching { stream(l, id) }.onFailure { Log.w(TAG, "sending", it) }; talking = false }
                } }
                if (m.has(31)) { Log.i(TAG, "the TV has heard enough"); talking = false }
            }
        }

        /**
         * The sound itself, bare: the TV hands every byte of field 31 to the assistant. (Descriptions
         * of this protocol wrap it with the session's number; those 5 extra bytes shift the 16-bit
         * samples by one byte, and all of it turns into noise.)
         */
        private fun stream(l: Link, id: Long) {
            var total = 0; var loudest = 0
            while (true) {
                val b = sound.take()
                if (b.isEmpty()) break
                l.send(Proto().bytes(31, b)); total += b.size
                for (i in 0 until b.size - 1 step 2) loudest = maxOf(loudest, kotlin.math.abs((b[i + 1].toInt() shl 8) or (b[i].toInt() and 255)))
            }
            l.send(Proto().sub(32, Proto().num(1, id)))
            Log.i(TAG, "sent ${total / (RATE * 2 / 1000)} ms of sound, loudest $loudest")
            if (total > 0 && loudest == 0) said.tryEmit("The phone's microphone gave no sound. Is another app using it, or is it turned off in the quick settings?")
        }
    }

    // ---- Pairing (Google's "polo") ---------------------------------------------------------

    private fun pair(host: String) {
        val l = Link(host, 6467, null)
        try {
            fun msg() = Proto().num(1, 2).num(2, 200)
            fun answer(field: Int): Proto.In {
                val m = l.read(10_000) ?: throw IOException("no answer while pairing")
                if (m.num(2) != 200L) throw IOException("pairing refused (${m.num(2)})")
                return m.sub(field) ?: throw IOException("unexpected answer while pairing")
            }
            val hex = Proto().num(1, 3).num(2, 6)   // 6 characters, 0-9 A-F
            l.send(msg().sub(10, Proto().str(1, "atvremote").str(2, "Ghost Remote"))); answer(11)
            l.send(msg().sub(20, Proto().sub(1, hex).num(3, 1))); answer(20)
            l.send(msg().sub(30, Proto().sub(1, hex).num(2, 1))); answer(31)
            codes.clear(); state.value = State.NeedCode
            while (true) {
                val c = codes.poll(300, TimeUnit.MILLISECONDS)
                if (c == null) {   // still there? (Back on the TV closes its code screen)
                    try { l.read(50) } catch (e: IOException) { said.tryEmit("The TV closed its code screen. Tap Voice for a new one."); return }
                    continue
                }
                if (c.isEmpty()) return
                val code = runCatching { c.chunked(2).map { it.toInt(16).toByte() }.toByteArray() }.getOrNull()
                // The code proves both ends: it's made from both certificates.
                val h = MessageDigest.getInstance("SHA-256")
                for (k in listOf(own().publicKey as RSAPublicKey, l.tv.publicKey as RSAPublicKey)) { h.update(plain(k.modulus)); h.update(plain(k.publicExponent)) }
                if (code != null && code.size == 3) h.update(code, 1, 2)
                val secret = h.digest()
                if (code == null || code.size != 3 || secret[0] != code[0]) { state.value = State.BadCode; continue }
                l.send(msg().sub(40, Proto().bytes(1, secret))); answer(41)
                break
            }
            prefs().edit().putString("tv", Base64.encodeToString(l.tv.encoded, Base64.NO_WRAP)).apply()
            Log.i(TAG, "paired")
            said.tryEmit("Ready. Tap Voice and speak.")
        } finally { l.close() }
    }

    private fun plain(n: BigInteger) = n.toByteArray().let { if (it.size > 1 && it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it }
    private fun pinned(): ByteArray? = prefs().getString("tv", null)?.let { Base64.decode(it, Base64.DEFAULT) }

    // ---- The connection --------------------------------------------------------------------

    /** This phone's certificate; its key never leaves the phone's key store. */
    @Synchronized private fun own(): X509Certificate {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias(KEY)) {
            val year = 365L * 24 * 3600 * 1000; val t = System.currentTimeMillis()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
                initialize(KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(2048).setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(false)
                    .setCertificateSubject(X500Principal("CN=Ghost Remote")).setCertificateSerialNumber(BigInteger.valueOf(t))
                    .setCertificateNotBefore(java.util.Date(t - 24 * 3600 * 1000)).setCertificateNotAfter(java.util.Date(t + 20 * year)).build())
            }.generateKeyPair()
        }
        return ks.getCertificate(KEY) as X509Certificate
    }

    /** To the TV's remote service. [pin]: only the TV that was paired; null while pairing (the code checks it). */
    private class Link(host: String, port: Int, pin: ByteArray?) {
        var features = 0L
        private val s: SSLSocket
        private val input: DataInputStream
        val tv: X509Certificate

        init {
            val cert = own()
            val key = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(KEY, null) as PrivateKey
            val keys = object : X509ExtendedKeyManager() {
                override fun getClientAliases(t: String?, i: Array<Principal>?) = arrayOf(KEY)
                override fun chooseClientAlias(t: Array<String>?, i: Array<Principal>?, s: Socket?) = KEY
                override fun getServerAliases(t: String?, i: Array<Principal>?): Array<String>? = null
                override fun chooseServerAlias(t: String?, i: Array<Principal>?, s: Socket?): String? = null
                override fun getCertificateChain(a: String?) = arrayOf(cert)
                override fun getPrivateKey(a: String?) = key
            }
            // It signs its own certificate, so it's checked against the one from the pairing.
            val trust = @SuppressLint("CustomX509TrustManager") object : X509TrustManager {
                override fun checkClientTrusted(c: Array<X509Certificate>, t: String) = throw CertificateException()
                override fun checkServerTrusted(c: Array<X509Certificate>, t: String) {
                    if (c.isEmpty() || pin != null && !c[0].encoded.contentEquals(pin)) throw CertificateException("not the TV this phone was paired with")
                }
                override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
            }
            val plain = Socket()
            try {
                try { plain.connect(InetSocketAddress(host, port), 3000) } catch (e: IOException) { throw NoVoice() }
                plain.tcpNoDelay = true; plain.soTimeout = 6000
                s = SSLContext.getInstance("TLS").apply { init(arrayOf(keys), arrayOf(trust), null) }.socketFactory.createSocket(plain, host, port, true) as SSLSocket
                s.startHandshake()
                tv = s.session.peerCertificates[0] as X509Certificate
                input = DataInputStream(s.inputStream.buffered())
            } catch (e: Throwable) { runCatching { plain.close() }; throw e }
        }

        fun close() { runCatching { s.close() } }
        @Synchronized fun send(p: Proto) { val b = p.done(); s.outputStream.write(Proto().raw(b).done()); s.outputStream.flush() }
        fun key(code: Long) = send(Proto().sub(10, Proto().num(1, code).num(2, 3)))

        /** The next message, or null when none comes in [ms]. */
        fun read(ms: Int): Proto.In? {
            s.soTimeout = ms
            val first = try { input.readUnsignedByte() } catch (e: java.net.SocketTimeoutException) { return null }
            s.soTimeout = 6000
            var n = first and 127; var shift = 7; var b = first
            while (b and 128 != 0) { b = input.readUnsignedByte(); n = n or ((b and 127) shl shift); shift += 7; if (shift > 28) throw IOException("bad length") }
            if (n < 0 || n > 1 shl 20) throw IOException("bad length")
            return Proto.In(ByteArray(n).also { input.readFully(it) })
        }
    }

    /** As much of protobuf as this needs. */
    private class Proto {
        private val o = ByteArrayOutputStream()
        private fun varint(v: Long) { var x = v; while (x and 127L.inv() != 0L) { o.write(((x and 127) or 128).toInt()); x = x ushr 7 }; o.write(x.toInt()) }
        fun num(f: Int, v: Long) = apply { varint(f * 8L); varint(v) }
        fun bytes(f: Int, b: ByteArray) = apply { varint(f * 8L + 2); varint(b.size.toLong()); o.write(b) }
        fun str(f: Int, s: String) = bytes(f, s.toByteArray())
        fun sub(f: Int, p: Proto) = bytes(f, p.done())
        fun raw(b: ByteArray) = apply { varint(b.size.toLong()); o.write(b) }
        fun done(): ByteArray = o.toByteArray()

        class In(b: ByteArray) {
            private val nums = HashMap<Int, Long>(); private val parts = HashMap<Int, ByteArray>()
            init {
                var i = 0
                fun varint(): Long { var v = 0L; var s = 0; while (true) { if (i >= b.size || s > 63) throw IOException("bad message"); val c = b[i++].toInt(); v = v or ((c and 127).toLong() shl s); if (c and 128 == 0) return v; s += 7 } }
                while (i < b.size) {
                    val tag = varint(); val f = (tag ushr 3).toInt()
                    when ((tag and 7).toInt()) {
                        0 -> nums[f] = varint()
                        2 -> { val n = varint(); if (n < 0 || n > b.size - i) throw IOException("bad message"); parts[f] = b.copyOfRange(i, i + n.toInt()); i += n.toInt() }
                        1 -> i += 8
                        5 -> i += 4
                        else -> throw IOException("bad message")
                    }
                }
            }
            fun num(f: Int) = nums[f]
            fun has(f: Int) = f in parts
            fun sub(f: Int) = parts[f]?.let { In(it) }
        }
    }
}
