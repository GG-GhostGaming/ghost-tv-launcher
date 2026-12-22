package online.ghostnode.tvlauncher

import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * What the player tells Jellyfin (started, how far, stopped), one after the other in the order
 * it happened. The server doesn't announce plain progress to other screens, so Home asks here
 * first: [settle] waits for what's still on its way, and Home's rows then have it.
 */
object WatchReports {
    private val line = Executors.newSingleThreadExecutor { Thread(it, "watch-reports").apply { isDaemon = true } }
    @Volatile private var last: Future<*>? = null
    @Volatile private var late = false

    fun send(report: () -> Unit) {
        last = line.submit {
            runCatching(report).onFailure { Log.w("GhostJellyfin", "report", it) }
            // Home stopped waiting for this one: it loads again.
            if (late) { late = false; Handler(Looper.getMainLooper()).post { JellyfinLive.refresh("late progress") } }
        }
    }

    /** Waits (not on the main thread) until everything sent so far has reached the server, [ms] at most. */
    fun settle(ms: Long) {
        val f = last ?: return
        if (runCatching { f.get(ms, TimeUnit.MILLISECONDS) }.isFailure && !f.isDone) late = true
    }
}
