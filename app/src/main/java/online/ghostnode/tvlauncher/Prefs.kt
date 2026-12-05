package online.ghostnode.tvlauncher

import android.content.Context
import android.content.SharedPreferences
import java.util.UUID

/** All user settings. Stored in app-private SharedPreferences. */
class Prefs(ctx: Context) {
    private val p: SharedPreferences = ctx.getSharedPreferences("ghost", Context.MODE_PRIVATE)

    // Appearance
    var accent: Long
        get() = p.getLong("accent", 0xFF8AB4F8)
        set(v) = p.edit().putLong("accent", v).apply()
    var clock24h: Boolean
        get() = p.getBoolean("clock24h", false)
        set(v) = p.edit().putBoolean("clock24h", v).apply()

    // Apps row: pinned package order (comma separated); hidden packages
    var pinned: List<String>
        get() = p.getString("pinned", "")!!.split(',').filter { it.isNotBlank() }
        set(v) = p.edit().putString("pinned", v.joinToString(",")).apply()
    var hidden: Set<String>
        get() = p.getStringSet("hidden", emptySet())!!
        set(v) = p.edit().putStringSet("hidden", v).apply()

    // Jellyfin
    var jfServer: String
        get() = p.getString("jf_server", "")!!
        set(v) = p.edit().putString("jf_server", v.trimEnd('/')).apply()
    var jfToken: String
        get() = p.getString("jf_token", "")!!
        set(v) = p.edit().putString("jf_token", v).apply()
    var jfUserId: String
        get() = p.getString("jf_user", "")!!
        set(v) = p.edit().putString("jf_user", v).apply()
    var jfUserName: String
        get() = p.getString("jf_user_name", "")!!
        set(v) = p.edit().putString("jf_user_name", v).apply()
    val deviceId: String
        get() = p.getString("device_id", null) ?: UUID.randomUUID().toString().also {
            p.edit().putString("device_id", it).apply()
        }

    // Home Assistant
    var haUrl: String
        get() = p.getString("ha_url", "")!!
        set(v) = p.edit().putString("ha_url", v.trimEnd('/')).apply()
    var haToken: String
        get() = p.getString("ha_token", "")!!
        set(v) = p.edit().putString("ha_token", v).apply()
    var haEntities: List<String>
        get() = p.getString("ha_entities", "")!!.split(',').filter { it.isNotBlank() }
        set(v) = p.edit().putString("ha_entities", v.joinToString(",")).apply()

    // Screensaver
    var saverFolder: String
        get() = p.getString("saver_folder", "/sdcard/Movies/GhostSaver")!!
        set(v) = p.edit().putString("saver_folder", v).apply()
    var saverUseJellyfin: Boolean
        get() = p.getBoolean("saver_jf", false)
        set(v) = p.edit().putBoolean("saver_jf", v).apply()
    var saverClock: Boolean
        get() = p.getBoolean("saver_clock", true)
        set(v) = p.edit().putBoolean("saver_clock", v).apply()

    // Quick settings panel
    var qsTiles: List<String>
        get() = p.getString("qs_tiles", null)?.split(',')?.filter { it.isNotBlank() } ?: QuickTiles.defaults
        set(v) = p.edit().putString("qs_tiles", v.joinToString(",")).apply()
    var qsLeft: Boolean
        get() = p.getBoolean("qs_left", false)
        set(v) = p.edit().putBoolean("qs_left", v).apply()
    var qsWide: Boolean
        get() = p.getBoolean("qs_wide", false)
        set(v) = p.edit().putBoolean("qs_wide", v).apply()
    var qsVolume: Boolean
        get() = p.getBoolean("qs_volume", false)
        set(v) = p.edit().putBoolean("qs_volume", v).apply()
    var qsNotifications: Boolean
        get() = p.getBoolean("qs_notif", true)
        set(v) = p.edit().putBoolean("qs_notif", v).apply()
    var qsDim: Boolean
        get() = p.getBoolean("qs_dim", true)
        set(v) = p.edit().putBoolean("qs_dim", v).apply()
    /** Sleep timer: elapsedRealtime when the TV goes to standby, 0 = off. */
    var sleepAt: Long
        get() = p.getLong("sleep_at", 0L)
        set(v) = p.edit().putLong("sleep_at", v).apply()
}
