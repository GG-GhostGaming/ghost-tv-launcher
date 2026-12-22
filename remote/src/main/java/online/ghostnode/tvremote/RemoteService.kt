package online.ghostnode.tvremote

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Keeps Ghost Remote connected while the app is closed, so what the TV plays shows up in the
 * phone's media controls (notification shade, lock screen, Samsung's Now bar) and can be
 * paused, skipped and seeked from there. One quiet "connected" notification otherwise.
 * Off in the app's settings ("Media controls when closed") = nothing runs in the background.
 */
class RemoteService : Service() {
    companion object {
        private const val CH_MEDIA = "media"
        private const val CH_LINK = "link"
        private const val ID = 7
        fun start(ctx: Context) { runCatching { ctx.startForegroundService(Intent(ctx, RemoteService::class.java)) } }
        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, RemoteService::class.java)) }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var session: MediaSession

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_MEDIA, "TV media controls", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_LINK, "Connected to the TV", NotificationManager.IMPORTANCE_MIN))
        session = MediaSession(this, "GhostRemote").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = TvLink.mediaCmd("play")
                override fun onPause() = TvLink.mediaCmd("pause")
                override fun onSkipToNext() = TvLink.mediaCmd("next")
                override fun onSkipToPrevious() = TvLink.mediaCmd("prev")
                override fun onFastForward() = TvLink.mediaCmd("ff")
                override fun onRewind() = TvLink.mediaCmd("rew")
                override fun onSeekTo(pos: Long) = TvLink.mediaCmd("seek", pos)
                override fun onStop() = TvLink.mediaCmd("stop")
            })
        }
        startFg(linkNotification(null))
        TvLink.hold(this, "service")
        scope.launch {
            TvLink.status.combine(TvLink.media) { s, m -> s to m }.collect { (s, m) -> update(s, m) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    private fun startFg(n: Notification) {
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(ID, n)
    }

    private fun openApp() = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)

    private fun linkNotification(tv: String?) = Notification.Builder(this, CH_LINK)
        .setSmallIcon(R.drawable.ic_remote)
        .setContentTitle(tv?.let { "Connected to $it" } ?: "Looking for Ghost TV")
        .setContentText("Media controls appear here when the TV plays something")
        .setContentIntent(openApp()).setOngoing(true).build()

    private fun update(s: Status, m: Media?) {
        val nm = getSystemService(NotificationManager::class.java)
        if (m == null || s !is Status.Connected) {
            session.isActive = false
            nm.notify(ID, linkNotification((s as? Status.Connected)?.tv))
            return
        }
        session.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, m.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, m.sub)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, m.dur)
            .apply { m.art?.let { putBitmap(MediaMetadata.METADATA_KEY_ART, it) } }
            .build())
        session.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO or
                PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND or PlaybackState.ACTION_STOP)
            .setState(if (m.playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, m.pos, if (m.playing) 1f else 0f, m.at)
            .build())
        session.isActive = true
        fun act(icon: Int, title: String, a: String) = Notification.Action.Builder(Icon.createWithResource(this, icon), title,
            PendingIntent.getBroadcast(this, a.hashCode(), Intent(this, MediaButton::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)).build()
        val n = Notification.Builder(this, CH_MEDIA)
            .setSmallIcon(R.drawable.ic_remote)
            .setContentTitle(m.title).setContentText(m.sub.ifEmpty { s.tv })
            .setSubText(s.tv)
            .apply { m.art?.let { setLargeIcon(it) } }
            .setContentIntent(openApp()).setOngoing(m.playing)
            .addAction(act(android.R.drawable.ic_media_previous, "Previous", "prev"))
            .addAction(if (m.playing) act(android.R.drawable.ic_media_pause, "Pause", "pause") else act(android.R.drawable.ic_media_play, "Play", "play"))
            .addAction(act(android.R.drawable.ic_media_next, "Next", "next"))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .build()
        nm.notify(ID, n)
    }

    override fun onDestroy() {
        scope.cancel(); session.release(); TvLink.release("service"); super.onDestroy()
    }
}

/** The media notification's buttons. */
class MediaButton : android.content.BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) { TvLink.init(c); i.action?.let { TvLink.mediaCmd(it) } }
}
