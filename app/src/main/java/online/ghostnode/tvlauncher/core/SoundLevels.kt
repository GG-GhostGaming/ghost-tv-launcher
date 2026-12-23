package online.ghostnode.tvlauncher.core

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Parcel
import android.util.Log
import online.ghostnode.tvlauncher.Prefs

/**
 * A volume of its own for each kind of sound, like a phone has.
 *
 * Android keeps notifications, the assistant, alarms and so on apart, but on a TV it ties them
 * all to the one volume ("single volume"), and that can't be undone without root. What the shell
 * user can do is turn down a single player: so when a sound of a kind with its own level starts,
 * its player gets that level, on top of the TV's volume. The TV's volume stays the maximum.
 *
 * Android tells us when players come and go; nothing runs in between, and nothing is asked of
 * the shell unless a sound of a turned-down kind is there. Ghost TV's own navigation sounds have
 * their own level ([NavSounds]) and are left alone.
 */
object SoundLevels {
    private const val TAG = "GhostSounds"

    enum class Kind(val key: String, val title: String, vararg val usages: Int) {
        Alerts("alerts", "Notifications", AudioAttributes.USAGE_NOTIFICATION, AudioAttributes.USAGE_NOTIFICATION_EVENT, 7, 8, 9),
        Assistant("assistant", "Assistant", AudioAttributes.USAGE_ASSISTANT),
        Calls("calls", "Calls, ringtones and alarms", AudioAttributes.USAGE_NOTIFICATION_RINGTONE, AudioAttributes.USAGE_ALARM,
            AudioAttributes.USAGE_VOICE_COMMUNICATION, AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING),
        System("system", "System sounds", AudioAttributes.USAGE_ASSISTANCE_SONIFICATION);
        companion object { fun of(usage: Int) = entries.firstOrNull { usage in it.usages } }
    }

    /** A level (0-100) as loudness: squared, so equal steps sound about equal. */
    fun gain(level: Int): Float = (level.coerceIn(0, 100) / 100f).let { it * it }

    private var app: Context? = null
    private val worker by lazy { Handler(HandlerThread("GhostSoundLevels").apply { start() }.looper) }
    /** Players set so far and to what: so each is set once, and back to full when its level is. */
    private val set = HashMap<Int, Float>()

    private val callback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
            if (configs.any { wanted(it.audioAttributes.usage) < 1f } || set.isNotEmpty()) update()
        }
    }

    /** Once, from the key service. */
    fun start(ctx: Context) {
        if (app != null) return
        app = ctx.applicationContext
        Prefs(ctx).softerAlerts()
        ctx.getSystemService(AudioManager::class.java).registerAudioPlaybackCallback(callback, worker)
        Events.shellReady.watch("SoundLevels", now = true) { if (it) apply() }
    }

    /** A level changed: sounds already there follow. */
    fun apply() { worker.post { update() } }

    private fun wanted(usage: Int): Float {
        val c = app ?: return 1f
        return Kind.of(usage)?.let { gain(Prefs(c).soundLevel(it.key)) } ?: 1f
    }

    private fun update() {
        val c = app ?: return
        if (!Shell.available) return
        if (set.isEmpty() && Kind.entries.all { Prefs(c).soundLevel(it.key) >= 100 }) return
        runCatching {
            val there = HashSet<Int>()
            for (p in players(c)) {
                val id = call(p, "getPlayerInterfaceId") as Int
                there += id
                val usage = p.audioAttributes.usage
                if (usage == AudioAttributes.USAGE_ASSISTANCE_SONIFICATION && call(p, "getClientUid") == c.applicationInfo.uid) continue
                val v = wanted(usage)
                if (v == (set[id] ?: 1f)) continue
                val proxy = call(p, "getPlayerProxy") ?: continue
                proxy.javaClass.getMethod("setVolume", Float::class.javaPrimitiveType).invoke(proxy, v)
                if (v == 1f) set.remove(id) else set[id] = v
                Log.i(TAG, "player $id (${Kind.of(usage)?.title}) at $v")
            }
            set.keys.retainAll(there)
        }.onFailure { Log.w(TAG, "levels", it) }
    }

    private fun call(o: Any, method: String): Any? = o.javaClass.getMethod(method).invoke(o)

    /** Every player on the TV, with its volume control: only the shell user is given those. */
    private fun players(c: Context): List<AudioPlaybackConfiguration> {
        val code = code(c) ?: return emptyList()
        val b = rikka.shizuku.ShizukuBinderWrapper(rikka.shizuku.SystemServiceHelper.getSystemService("audio"))
        val data = Parcel.obtain(); val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken("android.media.IAudioService")
            b.transact(code, data, reply, 0)
            reply.readException()
            reply.createTypedArrayList(AudioPlaybackConfiguration.CREATOR).orEmpty()
        } finally { data.recycle(); reply.recycle() }
    }

    /** The call's number in this Android build; asked once per system version (apps can't look it up). */
    private fun code(c: Context): Int? {
        val p = c.getSharedPreferences("sound_levels", Context.MODE_PRIVATE)
        if (p.getString("build", "") == Build.FINGERPRINT) return p.getInt("code", 0)
        val n = Shell.tool("audiocode")?.lines()?.firstOrNull { it.startsWith("OK ") }?.removePrefix("OK ")?.toIntOrNull()
        if (n == null) { Log.w(TAG, "no call number"); return null }
        p.edit().putString("build", Build.FINGERPRINT).putInt("code", n).apply()
        return n
    }
}
