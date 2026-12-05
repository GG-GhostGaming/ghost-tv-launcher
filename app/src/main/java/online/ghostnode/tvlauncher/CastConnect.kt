package online.ghostnode.tvlauncher

import android.content.Context
import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import com.google.android.gms.cast.tv.CastReceiverContext
import com.google.android.gms.cast.tv.CastReceiverOptions
import com.google.android.gms.cast.tv.ReceiverOptionsProvider

/**
 * Cast Connect receiver: how a TV app shows up in the Google Home app (now playing,
 * play/pause, seek, skip) and to Cast senders. The TV's Cast service (mediashell)
 * reads our media session through this; the session itself is in PlayerActivity.
 * Only active while the player is open.
 */
object CastConnect {
    private const val TAG = "GhostCast"

    class Options : ReceiverOptionsProvider {
        override fun getOptions(context: Context): CastReceiverOptions =
            CastReceiverOptions.Builder(context).setStatusText("Ghost TV").build()
    }

    private var started = false

    @androidx.annotation.OptIn(UnstableApi::class)
    fun attach(ctx: Context, session: MediaSession) {
        try {
            val app = ctx.applicationContext
            val rc = runCatching { CastReceiverContext.getInstance() }.getOrNull()
                ?: run { CastReceiverContext.initInstance(app); CastReceiverContext.getInstance() }
            rc.mediaManager.setSessionCompatToken(session.sessionCompatToken)
            if (!started) { rc.start(); started = true }
            Log.i(TAG, "receiver started")
        } catch (t: Throwable) { Log.w(TAG, "Cast Connect unavailable", t) }
    }

    fun detach() {
        try {
            val rc = CastReceiverContext.getInstance()
            rc.mediaManager.setSessionCompatToken(null)
            if (started) { rc.stop(); started = false }
        } catch (_: Throwable) {}
    }
}
