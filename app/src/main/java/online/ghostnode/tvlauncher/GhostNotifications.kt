package online.ghostnode.tvlauncher

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Lets the quick panel list the TV's notifications, like Google TV's panel does.
 * Everything stays on the TV: nothing is stored or sent anywhere. Access is
 * granted through Shizuku (`cmd notification allow_listener`) the first time
 * the panel opens with notifications switched on.
 */
class GhostNotifications : NotificationListenerService() {
    companion object {
        private val _list = MutableStateFlow<List<StatusBarNotification>>(emptyList())
        val list: StateFlow<List<StatusBarNotification>> = _list
        @Volatile var instance: GhostNotifications? = null; private set

        fun dismiss(key: String) { instance?.cancelNotification(key) }
        fun dismissAll() { instance?.cancelAllNotifications() }
    }

    private fun refresh() {
        _list.value = try {
            activeNotifications.orEmpty()
                .filter { !it.isOngoing && it.notification.extras.getCharSequence("android.title") != null }
                .filter { it.packageName != packageName && it.packageName != "android" }
                // "<app> is running" foreground-service notices aren't real notifications.
                .filter { it.notification.flags and android.app.Notification.FLAG_FOREGROUND_SERVICE == 0 }
                .distinctBy { it.packageName + it.notification.extras.getCharSequence("android.title") }
                .sortedByDescending { it.postTime }
        } catch (_: Throwable) { emptyList() }
    }

    override fun onListenerConnected() { instance = this; refresh() }
    override fun onListenerDisconnected() { instance = null; _list.value = emptyList() }
    override fun onNotificationPosted(sbn: StatusBarNotification?, rankingMap: RankingMap?) {
        refresh()
        sbn ?: return
        // Pop-up, like Google TV's (see HeadsUp).
        if (!Prefs(this).notifPopups) return
        val r = Ranking()
        val importance = if (rankingMap?.getRanking(sbn.key, r) == true) r.importance else android.app.NotificationManager.IMPORTANCE_DEFAULT
        if (HeadsUp.wanted(sbn, importance, packageName)) HeadsUp.show(sbn)
    }
    override fun onNotificationRemoved(sbn: StatusBarNotification?) { sbn?.let { HeadsUp.forget(it.key) }; refresh() }
}
