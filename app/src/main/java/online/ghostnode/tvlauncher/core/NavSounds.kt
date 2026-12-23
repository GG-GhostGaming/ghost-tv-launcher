package online.ghostnode.tvlauncher.core

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import online.ghostnode.tvlauncher.MultiViewActivity
import online.ghostnode.tvlauncher.PlayerRoom
import online.ghostnode.tvlauncher.Prefs
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/**
 * Soft navigation sounds in Ghost TV's own screens: a low tick when the selection moves, a
 * rounder note for OK and a lower one for Back. The sounds are made here, not taken from anywhere.
 *
 * The key service reports each press ([key]); a move is only heard when a press really moved
 * the selection ([focused]), so the end of a row is silent and so is focus placed by the app.
 * Ticks in quick succession, tapped or held, get a little softer each ([SOFTER], down to [SOFTEST]):
 * the TV's own processing (night mode, Dolby) turns quiet sound up the longer it goes on, so
 * equal ticks were heard getting louder. Never closer than [GAP_MS]. Silent over a playing video
 * and in Multiview.
 */
object NavSounds {
    private const val TAG = "GhostSounds"
    private const val RATE = 48000
    private const val GAP_MS = 70L
    private const val MOVE_WINDOW_MS = 400L
    private const val HOLD_MAX_MS = 30_000L
    /** A pause this long and the next tick is at full level again. */
    private const val RUN_MS = 1200L
    private const val SOFTER = 0.92f    // -0.7 dB
    private const val SOFTEST = 0.5f    // -6 dB

    private var pool: SoundPool? = null
    private var move = 0; private var ok = 0; private var back = 0
    @Volatile private var gain = 0f
    private var pressAt = 0L
    /** The arrow is still down. Android makes the repeats after the key service, so they're never seen here. */
    private var down = false
    private var ticked = false
    private var lastAt = 0L
    private var share = 1f

    /** Reads the settings again; the sounds are only loaded while they're on. Main thread. */
    fun apply(ctx: Context) {
        val p = Prefs(ctx)
        gain = if (p.navSounds) SoundLevels.gain(p.navSoundLevel) else 0f
        if (!p.navSounds) { pool?.release(); pool = null; return }
        if (pool != null) return
        val sp = SoundPool.Builder().setMaxStreams(3).setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build()
        pool = sp
        val dir = ctx.applicationContext.cacheDir
        thread(isDaemon = true) {
            runCatching {
                val m = sp.load(wav(dir, "move", 0.045, 90.0, 392.0 to 0.20, 784.0 to 0.04), 1)
                val o = sp.load(wav(dir, "ok", 0.16, 32.0, 523.25 to 0.20, 784.0 to 0.10), 1)
                val b = sp.load(wav(dir, "back", 0.14, 34.0, 329.63 to 0.22, 493.88 to 0.06), 1)
                move = m; ok = o; back = b
            }.onFailure { Log.w(TAG, "navigation sounds", it) }
        }
    }

    /** A remote press, from the key service (main thread), before anything reacts to it. */
    fun key(ctx: Context, e: KeyEvent) {
        if (gain <= 0f) return
        if (e.action != KeyEvent.ACTION_DOWN) { down = false; return }
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                pressAt = SystemClock.uptimeMillis(); down = true; ticked = false
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BACK -> {
                ticked = true; down = false
                if (e.repeatCount == 0 && heard(ctx)) play(if (e.keyCode == KeyEvent.KEYCODE_BACK) back else ok, 1f)
            }
        }
    }

    /** Something in Ghost TV got the selection. */
    fun focused() {
        if (gain <= 0f || PlayerRoom.active || MultiViewActivity.foreground) return
        val now = SystemClock.uptimeMillis()
        // One press, one sound; more only while the arrow is held (up to a limit, in case its release was missed).
        val holding = down && ticked && now - pressAt < HOLD_MAX_MS
        if (!holding && (ticked || now - pressAt > MOVE_WINDOW_MS) || now - lastAt < GAP_MS) return
        share = if (now - lastAt > RUN_MS) 1f else (share * SOFTER).coerceAtLeast(SOFTEST)
        ticked = true; lastAt = now
        play(move, share)
    }

    /** What the level sounds like, for the setting. */
    fun sample() = play(ok, 1f)

    private fun heard(ctx: Context) = Events.frontApp.value == ctx.packageName && !PlayerRoom.active && !MultiViewActivity.foreground

    private fun play(id: Int, share: Float) {
        val v = gain * share
        if (id != 0 && v > 0f) pool?.play(id, v, v, 1, 0, 1f)
    }

    /** A short note as a WAV file: [tones] (Hz to loudness), fading at [decay]; no click at either end. */
    private fun wav(dir: File, name: String, seconds: Double, decay: Double, vararg tones: Pair<Double, Double>): String {
        val n = (seconds * RATE).toInt()
        val b = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + n * 2).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(n * 2)
        for (k in 0 until n) {
            val t = k.toDouble() / RATE
            val env = min(1.0, t / 0.004) * exp(-t * decay) * min(1.0, (n - k) / (0.005 * RATE))
            b.putShort((tones.sumOf { (f, a) -> sin(2 * PI * f * t) * a } * env * Short.MAX_VALUE).toInt().toShort())
        }
        return File(dir, "nav_$name.wav").apply { writeBytes(b.array()) }.path
    }
}
