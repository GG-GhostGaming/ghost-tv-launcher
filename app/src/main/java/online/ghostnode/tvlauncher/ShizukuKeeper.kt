package online.ghostnode.tvlauncher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Keeps Shizuku+ running. TCL's auto-start blocker ("TclAppBoot") can stop
 * Shizuku+'s own boot receiver, which leaves Ghost TV without updates, Home key
 * handling or the diagnostics log after a restart. If Shizuku isn't up a little
 * after boot, Ghost TV sends Shizuku+'s documented start broadcast
 * (af.shizuku.plus.api.START with the "auth" key from Shizuku+'s Intents screen)
 * and repeats it until Shizuku answers.
 */
object ShizukuKeeper {
    private const val TAG = "GhostShizukuKeeper"
    private const val PKG = "af.shizuku.plus.api"
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var watching = false

    fun startNow(ctx: Context): Boolean {
        val key = Prefs(ctx).shizukuKey
        if (key.isBlank()) { Log.w(TAG, "no Shizuku+ start key saved"); return false }
        return try {
            ctx.sendBroadcast(Intent("$PKG.START").setPackage(PKG).putExtra("auth", key).addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES))
            Log.i(TAG, "sent Shizuku+ START"); true
        } catch (t: Throwable) { Log.w(TAG, "start broadcast failed", t); false }
    }

    /** Watch for ~10 minutes: if Shizuku isn't running, ask Shizuku+ to start (every 30 s). */
    fun watch(ctx: Context) {
        if (watching) return
        watching = true
        val app = ctx.applicationContext
        var tries = 0
        val tick = object : Runnable {
            override fun run() {
                if (ShizukuShell.isRunning()) { Log.i(TAG, "Shizuku running"); watching = false; GhostLog.ensureRunning(app); return }
                if (++tries > 20) { Log.w(TAG, "gave up after $tries tries"); watching = false; return }
                startNow(app)
                main.postDelayed(this, 30_000)
            }
        }
        main.postDelayed(tick, 15_000)
    }
}

/** Boot: start watching Shizuku (Ghost TV is allowed to auto-start via appops AUTO_START). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Log.i("GhostShizukuKeeper", "boot: ${intent.action}")
        ShizukuKeeper.watch(ctx)
    }
}
